package com.denny.music;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RadialGradient;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.graphics.SurfaceTexture;
import android.view.Surface;
import android.view.TextureView;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.TouchDelegate;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Native full-screen player (stage-1 migration), replacing the WebView
 * player overlay. Layout/behaviour mirror the approved WebView look:
 * blurred dynamic cover background (pre-rendered once per song),
 * square full-width cover fading at the bottom, grabber, title/artist
 * + star + three-dot glass circles, dim active lyric preview, thin
 * scrubber, wide double-triangle transport, real volume slider,
 * Lirik/Acak/Ulangi/Antrean bottom row, "Denny's Phone".
 *
 * Lirik/Antrean panels fill the full height between header and
 * scrubber (meta + preview collapse away, no empty gap). Opening a
 * panel is ONE joined animation: a clone of the big cover shrinks/
 * rises into the small header cover while the panel fades/slides in;
 * tapping the small cover grows it back down. The clone starts
 * pixel-identical over the big cover (which hides at that instant,
 * invisibly) and the small header cover appears exactly at landing;
 * on return the big cover stays hidden until the clone lands — no
 * ghosting/overlap in either direction.
 *
 * State is polled from PlayerService every 250ms; PlayerService.
 * listener belongs to MainActivity and is never touched here.
 */
public class PlayerActivity extends Activity {

    private static final int MODE_NONE = 0, MODE_LYRICS = 1, MODE_QUEUE = 2;
    private static final int ACCENT = 0xFFFA2D55;
    private static final long PANEL_ANIM_MS = 420; // v1.7.8 BitChord

    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioManager audioManager;
    private float density;
    private int insetTop, insetBottom;
    private boolean insetsKnown = false;
    private boolean pendingOpenMorph = false;
    private boolean insetsDirtyDuringMorph = false;

    // Views
    private FrameLayout root, stage, panelContent;
    private SheetLayout sheet;
    private ImageView bgA, bgB;
    private View shadeView;
    private boolean bgAFront = true;
    // Garis putih kecil tengah atas (drag handle) dihilangkan
    // atas permintaan Denny; area sentuh tak terlihatnya tetap
    // ada supaya swipe/tap tutup dari atas tetap jalan.
    private View grabTouch;
    // Nama font lirik terakhir yang diterapkan ke LyricLineView
    // (pref "lyric_font"); dipakai onResume untuk menerapkan
    // perubahan dari Pengaturan tanpa membuka ulang pemutar.
    private String appliedLyricFont = null;
    private String appliedLyricSize = null;
    private String appliedRomanisation = null;
    private RoundedImageView bigCover, smallCover, flyCover;
    // v1.7.1 (Denny): Apple Music motion artwork over big cover.
    private TextureView motionView;
    private View motionFade;
    private int motionFadeColor = 0xFF1C1C1E;
    private Bitmap motionBackdrop; // v1.8.1 overlay fade = backdrop
    private int motionCoverH = 0;
    private MediaPlayer motionPlayer;
    private Surface motionSurface;
    private String motionForVid = "";
    private boolean motionDataSaverBlocked = false;
    private LinearLayout content, lower, panel, metaWrap, panelHead;
    private int metaOverlapPx = 0; // v1.8.0 preview overlap fade cover
    private TextView titleView, artistView, panelTitle, panelArtist;
    private TextView playingFrom, infoView, deviceView;
    private TextView queuePick;
    private boolean queueSelectMode;
    private final java.util.Set<Integer> queueSelected = new java.util.HashSet<>();
    private final List<TextView> actionLabels = new ArrayList<>();
    private IconView prevIcon, nextIcon, volLoIcon, volHiIcon, dotsIcon;
    // v1.6.7 warna dinamis dari cover (dua aksen).
    private int dyn1 = 0xFFFF9EC6, dyn2 = 0xFFB388FF;
    private PreviewLyricView preview; // v1.6.6 live sweep seperti halaman lirik
    private FrameLayout starBtn, dotsBtn, panelStarBtn, panelDotsBtn,
            panelShareBtn;
    private ValueAnimator panelAnimator;
    // Mini-bar <-> full-player morph: transform GPU saja
    // (scale/translation/alpha di atas hardware layer).
    private ValueAnimator sheetAnimator;
    private boolean sheetMorphing = false;
    private float sheetFraction = 0f; // posisi berjalan morph/drag
    private int sheetAnimToken = 0;
    // Kerja berat (bake cover, render lirik) yang datang
    // di tengah morph ditahan sampai mendarat: menjalankannya
    // di tengah animasi memaksa hardware layer full-screen
    // diraster ulang dan frame morph patah.
    private final List<Runnable> morphDeferred = new ArrayList<>();

    private void deferDuringMorph(Runnable r) {
        if (sheetMorphing) morphDeferred.add(r);
        else r.run();
    }
    private final Rect miniRect = new Rect(); // koordinat asli mini bar
    private final Rect miniCoverRect = new Rect(); // thumbnail asli
    private View morphDim;
    private float morphBaseBgAAlpha = 1f, morphBaseBgBAlpha = 0f;
    private float morphBaseShadeAlpha = 1f;
    private float morphBaseLowerAlpha = 1f, morphBasePanelAlpha = 0f;
    private float morphCoverLocalRadius = 0f;
    private float morphCoverVisualRadius = -1f;
    private final Rect panelClip = new Rect();
    private int panelAnimToken = 0;
    // Closing a panel while controls are auto-hidden: the
    // lower block fades/slides back in the last phase instead
    // of popping in at tap time (double seekbar).
    private boolean panelLowerReveal = false;
    // v1.1.0 auto-hide: in lyrics mode the bottom control block
    // folds away after ~5s idle (header stays), scroll/touch
    // brings it back and restarts the count, like the Music space.
    private boolean lowerHidden = false;
    private boolean lowerAnimating = false;
    // Direction of the running auto-hide animation, so a touch
    // stream cannot cancel/restart it on every MOVE event.
    private boolean lowerShowTarget = true;
    private long hideTimerArmedAt = 0;
    // Denny 2026-12-28: di halaman lirik pemutar muncul
    // hanya bila digeser ke bawah; geser ke atas tidak
    // memunculkannya otomatis.
    private float lyricsTouchDownX = 0, lyricsTouchDownY = 0;
    private boolean lyricsSwipeShown = false;
    private int lowerFullHeight = 0;
    private ValueAnimator lowerAnimator;
    private int lowerAnimToken = 0; // v1.1.3 supersede guard
    // v1.6.4: spacer fleksibel lower; dibekukan selama
    // animasi hilang/timbul kontrol (lihat animateLower).
    private final List<View> flexSpacers = new ArrayList<>();
    private final List<Float> flexSpacerWeights = new ArrayList<>();
    private boolean spacersFrozen = false;
    // v1.1.1 (D): in cover mode the lower block gets a definite
    // height (~56.5% of the screen) and weighted spacers inside it
    // distribute the slack, so seekbar/transport sit raised near
    // the centre of the lower half on any screen height instead of
    // bunching at the bottom under fixed huge gaps. In panel mode
    // it wraps content (spacers collapse) so lyrics/queue get the
    // full stage. The single panel animator morphs between the two.
    private int savedBigCoverH = 0;
    private int playMorphToken = 0;
    private final Runnable hideControlsRunnable = this::hideControls;
    private IconView starIcon, panelStarIcon;
    private ScrollView lyricsScroll, queueScroll;
    private LinearLayout lyricsBox, queueBox, queueRows;
    private TextView queueSub;
    private FrameLayout autoplayPill;
    private IconView autoplayIcon;
    private TextView autoplayLabel;
    private ScrubberView scrubber, volumeSlider;
    private CurvedTextView lyricsSourceChip;
    private View chipRowView;
    private TextView tCur, tRem;
    private FrameLayout playBtn;
    private IconView playIcon;
    private SpinnerView spinner;
    private FrameLayout actLyrics, actShuffle, actRepeat, actQueue;
    private IconView icoLyrics, icoShuffle, icoRepeat, icoQueue;
    private TextView repeatOne;

    // State
    private InnerTube.Song song;
    private String songVid = "";
    private int panelMode = MODE_NONE;
    private boolean panelAnimating = false;
    private int metaWrapFullHeight = 0;
    private Bitmap rawCover, fadedCover;
    // v1.3.3: feathered-edge cover for the panel morph,
    // baked once per song (edges melt into the background
    // during the morph, Denny: tepi jangan patah kasar).
    private Bitmap featheredCover, featheredFor;
    // v1.5.7: fraksi bitmap cover yang terlihat di stage saat
    // fade terakhir dibake; stage berubah -> bake ulang.
    private float bakedFadeEnd = -1f;
    private float flyRadiusPx = 0f;
    private String coverForVid = "";
    private String coverForUrl = "";
    private LyricsEngine.Result lyrics;
    private String lyricsForVid = "";
    private boolean lyricsLoading = false;
    private int activeLine = -1;
    private final List<LyricLineView> lineViews = new ArrayList<>();
    private final List<InterludeDotsView> dotsViews = new ArrayList<>();
    private int previewIdx = -2;
    // v1.27.6: indeks bait atas preview dua bait, -1 = satu bait.
    private int previewUpperIdx = -1;
    private LyricsEngine.Result previewModeFor;
    private boolean previewWordMode = false;
    private long lyricsUserScrollAt = 0;
    // v1.0.10 smooth lyrics (like the Music space, was "kaku banget"):
    // a per-frame Choreographer loop drives an interpolated sync
    // clock (250ms poll alone made words/scroll jump in steps),
    // word feathering, line scale/alpha easing and critically
    // damped auto-scroll.
    private boolean lyricFrameRunning = false;
    private int lyricClockBasePos = 0;
    private long lyricClockBaseAt = 0;
    // v1.7.8 LyricClock ala ReChord: jam jalan sendiri,
    // bacaan poll menyetir; tidak pernah mundur kecuali
    // lompatan seek besar.
    private double clockPos = -1;
    private long clockAt = 0;
    private int clockTargetPos = 0;
    private long clockTargetAt = 0;
    private int lyricOffsetMs = 0;
    private float lyricScrollPos = -1f;
    private long lastLyricFrameAt = 0;
    // v1.6.5 (Denny): fokus sorotan jangan naik-turun mencari.
    // Akar lama: auto-scroll redaman eksponensial mengejar
    // target yang terus bergerak (tinggi fold backing/
    // romanisasi/interlude mengubah posisi baris), jadi blok
    // lirik meluncur naik-turun seperti mencari baris yang
    // disorot. Sekarang: satu animasi langsung berdurasi tetap
    // ke baris fokus setiap fokus berganti / kembali dari
    // scroll manual / seek jauh, lalu baris fokus DIPAKU di
    // posisi layarnya (kompensasi perubahan tinggi di atasnya)
    // sampai fokus berganti lagi.
    private int lyricFocusKey = Integer.MIN_VALUE;
    private float lyricScrollAnimFrom = 0f;
    private float lyricScrollAnimTo = 0f;
    private int lyricScrollAnimTop = -1;
    private long lyricScrollAnimStart = 0;
    private int lyricScrollAnimDur = 0;
    private boolean lyricScrollAnimActive = false;
    private int lyricFocusTop = -1;
    private View lyricFocusEl = null; // v1.6.6 paku fokus pasca-layout
    private int lastQueueVersion = -1, lastQueueIndex = -1;
    private boolean queueBuiltForOpen = false;
    private boolean scrubbing = false, volumeDragging = false;
    private boolean lastFav = false, lastPlaying = false, lastBuffering = false;
    private int lastTimeSec = -1, lastRemSec = -1;
    private String lastThumbRaw = null, lastThumb800 = "";
    private boolean lastShuffle = false, lastAutoplay = true;
    private int lastRepeat = 0;
    private boolean finishing = false;
    // v1.21: state jujur pemutar (audit mega/sapuan).
    private boolean resumed = false;
    private boolean playStateSynced = false;
    private int lyricFrameGen = 0;
    private int switchPanelToken = 0;
    private int originTab = -1;
    private long seenCacheGen = AppleArt.cacheGeneration();
    private String motionKey = "";
    private String motionEnrichForVid = "";
    private long motionProvenCheckAt = 0;
    private int motionGen = 0;
    private int motionErrorRetries = 0;
    private String metaSig = "";
    private int lastIndexSeen = -1;
    private int queueBuiltVersion = -1;
    private int queueWindowStart = 0;
    private String dragVid = "";
    private int dragScrollComp = 0;
    private int dragVersion = -1;
    private String scrubVid = "";
    private int scrubDurMs = 0;
    private int swipePointerId = -1;
    private long lastRoutedCheckAt = 0;
    private long modesSentAt = 0;
    private boolean lyricsOffline = false;
    private static final int A11Y_MOVE_UP = View.generateViewId();
    private static final int A11Y_MOVE_DOWN = View.generateViewId();
    private static final int A11Y_DELETE_QUEUE = View.generateViewId();

    // Queue drag-reorder
    private View dragRow;
    private int dragFrom = -1, dragTarget = -1, dragRowHeight = 0;
    private float dragStartRawY = 0, lastTouchRawY = 0;

    // Swipe-down-to-close
    private float swipeStartY = 0, swipeStartX = 0, swipeDy = 0;
    private long swipeStartAt = 0;
    private boolean swipeTracking = false, swipeDragging = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.refreshAccent(this);
        if (PlayerService.currentSong() == null) {
            finish();
            return;
        }
        density = getResources().getDisplayMetrics().density;
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        originTab = getIntent() == null ? -1
                : getIntent().getIntExtra("tab", -1);
        lastShuffle = PlayerService.shuffle;
        lastRepeat = PlayerService.repeat;
        lastAutoplay = PlayerService.autoplay;
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        setupWindow();
        buildUi();
        setContentView(root);
        applyInsets();
        song = PlayerService.currentSong();
        onSongChanged(song, true);
        refresh();
        // v1.3.3 (Denny video): the mini bar itself grows
        // into the full player. The sheet starts exactly at
        // the mini-bar bounds (58dp pill, 16dp side margins,
        // above the dock, pill radius) over the translucent
        // window so the real mini underneath lines up, then
        // its bounds expand to full screen: cover/title/
        // controls are revealed in place, no slide, no fade,
        // no jump. Close runs the same morph in reverse.
        // Koordinat asli mini bar dari Main/Detail (compact/
        // expanded apa adanya, termasuk insetBottom).
        Intent mi = getIntent();
        if (mi != null && mi.hasExtra("miniLeft")) {
            miniRect.set(mi.getIntExtra("miniLeft", 0),
                    mi.getIntExtra("miniTop", 0),
                    mi.getIntExtra("miniRight", 0),
                    mi.getIntExtra("miniBottom", 0));
            if (mi.hasExtra("miniCoverLeft")) {
                miniCoverRect.set(
                        mi.getIntExtra("miniCoverLeft", 0),
                        mi.getIntExtra("miniCoverTop", 0),
                        mi.getIntExtra("miniCoverRight", 0),
                        mi.getIntExtra("miniCoverBottom", 0));
            }
        }
        // Denny 2026-12-28: posisi pemutar turun saat pertama
        // dibuka lalu naik lagi setelah lirik dibuka-tutup.
        // Akarnya morph mulai sebelum inset pertama tiba:
        // applyLowerNoneHeight ditahan selama morph, jadi
        // geometri akhir (foto kedua) baru diterapkan saat
        // panel lirik ditutup. Morph yang sama persis kini
        // dimulai setelah inset + layout pertama mendarat,
        // jadi posisi awal = posisi akhir terkunci.
        if (insetsKnown) {
            morphSheet(true, null);
        } else {
            pendingOpenMorph = true;
            // Cadangan bila inset tidak pernah datang.
            root.postDelayed(() -> {
                if (pendingOpenMorph && !finishing) {
                    pendingOpenMorph = false;
                    applyInsets();
                    morphSheet(true, null);
                }
            }, 400);
        }
        overridePendingTransition(0, 0);
    }

    private void setupWindow() {
        Window w = getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setStatusBarColor(Color.TRANSPARENT);
        applyKeepScreen();
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        }
        // Edge-to-edge with light (white) bar icons over the cover art.
        w.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        // Di atas cover: ikon selalu putih supaya terbaca.
        Ui.applySystemBars(w, true);
        w.getDecorView().setOnApplyWindowInsetsListener((v, insets) -> {
            insetTop = insets.getSystemWindowInsetTop();
            insetBottom = insets.getSystemWindowInsetBottom();
            insetsKnown = true;
            if (sheetMorphing) {
                // Jangan relayout di tengah morph (frame patah
                // + posisi bergeser); terapkan saat mendarat.
                insetsDirtyDuringMorph = true;
            } else {
                applyInsets();
            }
            if (pendingOpenMorph) {
                pendingOpenMorph = false;
                // Layout pertama selesai dulu, baru morph yang
                // sama dimulai dari geometri terkunci.
                root.postOnAnimation(() -> {
                    if (!finishing) morphSheet(true, null);
                });
            }
            return insets;
        });
    }

    /**
     * "Layar selalu nyala" satu pengaturan untuk pemutar
     * DAN halaman lirik: keduanya satu window yang sama,
     * flag dipasang/dilepas di window ini dan ditegaskan
     * lagi tiap onResume + tiap panel lirik dibuka, jadi
     * perubahan di Pengaturan langsung berlaku di kedua
     * mode tanpa membuka ulang pemutar.
     */
    private void applyKeepScreen() {
        try {
            Window w = getWindow();
            // Jeda di mode cover tidak menahan layar nyala;
            // halaman lirik tetap (dibaca saat jeda).
            boolean want = SettingsActivity.savedKeepScreen(this)
                    && (PlayerService.playing
                            || panelMode == MODE_LYRICS);
            if (want) {
                w.addFlags(
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                w.clearFlags(
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        } catch (Throwable ignored) {}
    }

    private void applyInsets() {
        if (panel != null) {
            panel.setPadding(dp(26), insetTop + dp(16), dp(26), dp(4));
        }
        if (lower != null) {
            lower.setPadding(dp(28), 0, dp(28), insetBottom + dp(14)); // v1.4.7 raise bottom block, 4 icons cut off in lyrics/queue
            if (panelMode == MODE_NONE) {
                applyLowerNoneHeight();
            } else if (!lowerHidden && !lowerAnimating
                    && !panelAnimating) {
                // Panel mode wraps content; re-wrap after an inset
                // change so the explicit animated height never goes
                // stale (weighted spacers collapse to 0 when wrapping).
                ViewGroup.LayoutParams lp = lower.getLayoutParams();
                int h = lowerHeightForPanel();
                if (lp.height != h) {
                    lp.height = h;
                    lower.setLayoutParams(lp);
                }
                applyPanelHeight();
            }
        }
    }

    // ---- UI construction -------------------------------------------------------

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.TRANSPARENT);

        // Halaman di belakang sedikit mengabu selama morph
        // buka/tutup seperti mock/video; hilang di kedua ujung.
        morphDim = new View(this);
        morphDim.setBackgroundColor(Color.BLACK);
        morphDim.setAlpha(0f);
        morphDim.setVisibility(View.GONE);
        root.addView(morphDim, matchParent());

        sheet = new SheetLayout(this);
        // v1.7.5 (Denny video): jangan gambar sheet sebelum
        // frame pertama morph diterapkan -- frame penuh
        // sesaat di atas Beranda = cover melayang.
        sheet.setVisibility(View.INVISIBLE);
        root.addView(sheet, matchParent());

        // Blurred dynamic background, two layers for crossfade per song.
        bgA = bgImageView();
        bgB = bgImageView();
        bgA.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        bgB.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        bgB.setAlpha(0f);
        sheet.addView(bgA, matchParent());
        sheet.addView(bgB, matchParent());
        shadeView = new View(this);
        View shade = shadeView;
        // v1.5.7: shade bawah lebih kuat bertahap supaya latar
        // blur di belakang judul/kontrol lebih gelap menyatu
        // dengan tepi bawah cover (di bawah content, cover
        // solid di atas tidak ikut digelapkan).
        applyShade(shade);
        sheet.addView(shade, matchParent());

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        // Meta title (inside lower) is drawn translated up over
        // the stage during the panel morph; never clip it.
        content.setClipChildren(false);
        sheet.addView(content, matchParent());

        stage = new FrameLayout(this);
        content.addView(stage, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        bigCover = new RoundedImageView(this);
        bigCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bigCover.setTopCrop(true); // v1.5.6 atas utuh, crop hanya bawah (fade)
        // Transparent so the long bottom fade reveals the blurred
        // dynamic background instead of a dark block (v1.0.10).
        bigCover.setBackgroundColor(Color.TRANSPARENT);
        bigCover.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams coverLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(300), Gravity.TOP);
        // v1.5.7 (Denny): cover naik sampai atas tanpa dipotong
        // (topMargin 14 v1.5.5 dibuang; atas utuh dari top-crop
        // v1.5.6). Tinggi cover tetap min(lebar,stage) dan lower
        // tidak diubah, jadi judul/kontrol tidak lompat/tertutup;
        // batas bawah cover naik 14dp menjauhi judul. Rect morph
        // closePanel (0,0,...) kini persis posisi cover asli.
        coverLp.topMargin = 0;
        stage.addView(bigCover, coverLp);
        motionView = new TextureView(this);
        motionView.setOpaque(false);
        motionView.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        motionView.setAlpha(0f);
        FrameLayout.LayoutParams motionLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(300), Gravity.TOP);
        stage.addView(motionView, motionLp);
        // v1.7.3 (Denny): batas bawah cover BERGERAK menyatu
        // latar di pemutar juga -- overlay gradasi ke warna
        // latar blur di atas TextureView video, meniru
        // fadeBottom cover diam (video persegi = garis keras).
        motionFade = new View(this);
        motionFade.setVisibility(View.INVISIBLE); // v1.8.0
        stage.setClipChildren(false);
        stage.setClipToPadding(false);
        updateMotionFade();
        // v1.7.4 (Denny): fade memanjang 150dp melewati tepi
        // bawah cover, meleleh ke latar (bukan garis kasar).
        FrameLayout.LayoutParams fadeLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(300) + dp(56), Gravity.TOP);
        stage.addView(motionFade, fadeLp);
        stage.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            // v1.6.2: stage memanjang saat kontrol lirik
            // hilang; cover besar tidak terlihat di mode panel,
            // jangan resize/rebake fade-nya per frame animasi.
            if (panelAnimating || sheetMorphing || lowerAnimating
                    || panelMode != MODE_NONE) return;
            int w = r - l, h = b - t;
            int coverH = Math.min(w, h);
            ViewGroup.LayoutParams lp = bigCover.getLayoutParams();
            if (lp.height != coverH) {
                lp.height = coverH;
                bigCover.setLayoutParams(lp);
            }
            ViewGroup.LayoutParams mlp = motionView.getLayoutParams();
            if (mlp.height != coverH) {
                mlp.height = coverH;
                motionView.setLayoutParams(mlp);
            }
            if (motionFade != null) {
                ViewGroup.LayoutParams flp = motionFade.getLayoutParams();
                if (flp.height != coverH + dp(56)) {
                    flp.height = coverH + dp(56);
                    motionFade.setLayoutParams(flp);
                    motionCoverH = coverH;
                    updateMotionFade();
                }
            }
            // v1.5.7: fraksi cover terlihat berubah (layout
            // pertama/resize) -> bake ulang fade agar transparan
            // tepat di tepi bawah view, bukan kepotong di tengah
            // fade. Hanya saat beda >2%, bukan tiap layout.
            if (rawCover != null && w > 0 && coverH > 0
                    && Math.abs(coverFadeEnd(rawCover, w, coverH)
                            - bakedFadeEnd) > 0.02f) {
                fadedCover = fadeBottom(rawCover);
                bigCover.setImageBitmap(fadedCover);
                featheredCover = null;
                featheredFor = null;
                featheredCover();
            }
        });

        buildPanel();
        // Denny 2026-12-28: halaman lirik setengah layar ke
        // bawah tidak bisa digeser (pas pemutar hilang),
        // antrean baris bawah juga. Akarnya panel anak
        // stage: panel memang digambar memanjang melewati
        // stage (clip mati), tapi sentuhan di area lower
        // tidak pernah ditawarkan ke stage karena titiknya
        // di luar batas stage, jadi tidak sampai ke
        // lyricsScroll/queueScroll. Sekarang panel lapisan
        // sheet TEPAT DI BAWAH content: batasnya setinggi
        // panelHeightShown/Hidden dari atas layar, urutan
        // gambar sama seperti dulu (latar blur -> panel ->
        // content/lower/kontrol di atasnya, chip "Lirik
        // oleh" dan seekbar tidak tertelan), dan sentuhan
        // di strip bawah yang tidak dikonsumsi kontrol
        // jatuh ke panel sehingga lirik/antrean bisa
        // digeser dari sana. Geometri pemutar, panel, dan
        // kontrol tidak berubah sama sekali.
        sheet.addView(panel, sheet.indexOfChild(content),
                matchParent());

        buildLower();
        content.addView(lower, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, lowerHeightForNone()));
        // Recompute the cover-mode lower height when the real
        // content height lands (first layout / resize). Guarded so
        // it never fights panel or auto-hide animations.
        content.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            if ((b - t) != (ob - ot) && panelMode == MODE_NONE
                    && !panelAnimating && !lowerAnimating) {
                applyLowerNoneHeight();
            }
        });

        // Tanpa garis putih drag handle (Denny): hanya area
        // sentuh tak terlihat di tengah atas, swipe/tap tutup
        // tetap jalan persis seperti sebelumnya.
        grabTouch = new View(this);
        FrameLayout.LayoutParams gtp = new FrameLayout.LayoutParams(dp(120), dp(48));
        gtp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        sheet.addView(grabTouch, gtp);
        grabTouch.setContentDescription(
                Lang.t(this, "Tutup pemutar"));
        grabTouch.setOnTouchListener(this::onSwipeTouch);

        // Flying cover clone for panel shrink/grow (topmost).
        flyCover = new RoundedImageView(this);
        flyCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        // v1.5.7: fly cover sama persis bigCover (top-crop).
        // Sebelumnya CENTER_CROP memotong atas+bawah sama rata,
        // jadi awal morph gambar bergeser/kepotong atas dibanding
        // cover besar; saat mendarat jadi kotak 52dp top-crop =
        // center-crop, sama persis smallCover.
        flyCover.setTopCrop(true);
        flyCover.setVisibility(View.GONE);
        // v1.7.6 (Denny video): elevation dibuang -- bayangan
        // persegi bounds besar bikin cover morph kelihatan
        // kotak kasar melayang di tengah transisi lirik/antrean.
        flyCover.setElevation(0f);
        root.addView(flyCover, new FrameLayout.LayoutParams(dp(52), dp(52)));
        // Radius cover morph lewat outline GPU; provider
        // membaca radius lokal terakhir (dikuantisasi visual
        // di applySheetFraction supaya tidak redraw per frame).
        android.view.ViewOutlineProvider coverOutline =
                new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v,
                    android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(),
                        Math.max(0f, morphCoverLocalRadius));
            }
        };
        bigCover.setOutlineProvider(coverOutline);
        flyCover.setOutlineProvider(coverOutline);

        stage.setOnTouchListener(this::onSwipeTouch);
        lower.setOnTouchListener(this::onSwipeTouch);
    }

    private ImageView bgImageView() {
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        // Slight overscale so blur edges never show (JS uses inset:-48px).
        iv.setScaleX(1.18f);
        iv.setScaleY(1.18f);
        return iv;
    }

    private void buildPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(26), dp(16), dp(26), dp(4));
        panel.setClipToPadding(false); // v1.6.1 bleed lirik tidak kepotong padding
        panel.setVisibility(View.INVISIBLE);
        panel.setAlpha(0f);

        LinearLayout head = new LinearLayout(this);
        panelHead = head; // v1.8.0 fade header terpisah panelContent
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        smallCover = new RoundedImageView(this);
        smallCover.setRadius(dp(9));
        smallCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        smallCover.setBackgroundColor(0xFF2A2A2C);
        smallCover.setContentDescription("Kembali ke pemutar");
        smallCover.setOnClickListener(v -> closePanel());
        head.addView(smallCover, new LinearLayout.LayoutParams(dp(52), dp(52)));

        LinearLayout pm = new LinearLayout(this);
        pm.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams pmLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pmLp.leftMargin = dp(12);
        panelTitle = text("", 18, true, Color.WHITE);
        panelTitle.setSingleLine(true);
        panelTitle.setEllipsize(TextUtils.TruncateAt.END);
        panelArtist = text("", 15, false, argb(0.80f));
        panelArtist.setSingleLine(true);
        panelArtist.setEllipsize(TextUtils.TruncateAt.END);
        pm.addView(panelTitle);
        pm.addView(panelArtist);
        head.addView(pm, pmLp);

        panelStarIcon = new IconView(this, IconView.STAR);
        panelStarBtn = glassButton(panelStarIcon, v -> toggleFavorite());
        panelStarBtn.setContentDescription("Tambah ke favorit");
        panelStarBtn.setLayoutParams(
                new LinearLayout.LayoutParams(dp(42), dp(42)));
        head.addView(panelStarBtn);
        // Lyrics reference header: star + share glass circles.
        panelShareBtn = glassButton(new IconView(this, IconView.SHARE),
                v -> shareCurrent());
        panelShareBtn.setContentDescription("Bagikan lagu");
        LinearLayout.LayoutParams shareLp =
                new LinearLayout.LayoutParams(dp(42), dp(42));
        shareLp.leftMargin = dp(10);
        panelShareBtn.setLayoutParams(shareLp);
        head.addView(panelShareBtn);
        panelDotsBtn = glassButton(new IconView(this, IconView.DOTS),
                v -> showSongMenu());
        panelDotsBtn.setContentDescription("Menu lagu");
        LinearLayout.LayoutParams dotsLp = new LinearLayout.LayoutParams(dp(42), dp(42));
        dotsLp.leftMargin = dp(10);
        panelDotsBtn.setLayoutParams(dotsLp);
        panelDotsBtn.setVisibility(View.GONE);
        head.addView(panelDotsBtn, dotsLp);
        panel.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        expandTouchTargets(head, panelStarBtn, panelShareBtn,
                panelDotsBtn);

        // v1.2.9: interlude dots are inline in the lyrics
        // list (InterludeDotsView), not a fixed row here.

        panelContent = new FrameLayout(this);
        panelContent.setClipChildren(true); // v1.6.1 baris di luar viewport tidak menggambar menimpa header/chip (dobel/kepotong)
        // Denny 2026-12-28: kata "crazy" kepotong ujung kanan.
        // Akarnya clip panelContent persis di padding panel
        // (26dp), sedangkan baris aktif terskala 1,03 dari
        // pivot kiri sehingga ujung teks melewati clip itu.
        // Clip dilebarkan 14dp ke dua sisi; posisi/lebar teks
        // dan antrean dikompensasi persis di bawah, jadi
        // tata letak tidak berubah, hanya huruf utuh.
        LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        pcLp.leftMargin = -dp(14);
        pcLp.rightMargin = -dp(14);
        panel.addView(panelContent, pcLp);

        // Lyrics scroll (fills the whole panel height).
        lyricsScroll = new ScrollView(this);
        lyricsScroll.setVerticalScrollBarEnabled(false);
        lyricsScroll.setVerticalFadingEdgeEnabled(true); // v1.5.8 tepi bawah memudar
        lyricsScroll.setFadingEdgeLength(dp(28));
        lyricsScroll.setFillViewport(true);
        // v1.6.1: lirik terpotong rapi tepat di tepi viewport
        // (panelContent clipChildren=true di atas).
        // v1.6.3-beta (Denny foto "Make"/"more" kepotong):
        // akar kepotongnya clip PER-BARIS di kontainer dalam
        // ini -- scale aktif 1,03 + shadow-blur + overhang
        // glyph melewati batas view baris lalu dipotong rata
        // oleh lyricsBox/lyricsScroll. Sekarang kontainer
        // dalam TIDAK memotong; satu-satunya clip adalah
        // viewport panelContent, jadi baris di luar viewport
        // tetap tidak menimpa header/chip/seekbar, tapi huruf
        // awal/akhir/atas baris yang kelihatan utuh.
        lyricsScroll.setClipChildren(false);
        lyricsScroll.setClipToPadding(false);
        lyricsBox = new LinearLayout(this);
        lyricsBox.setClipChildren(false);
        lyricsBox.setClipToPadding(false);
        lyricsBox.setOrientation(LinearLayout.VERTICAL);
        lyricsBox.setPadding(dp(8), dp(6), dp(8), dp(24)); // v1.6.1 +6: scroll melebar 6dp, teks tetap di x yang sama
        lyricsScroll.addView(lyricsBox, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        // v1.6.6 (Denny video geter): kompensasi paku fokus
        // lama dibaca di lyricFrame SEBELUM layout fold
        // diterapkan, jadi selalu telat satu frame dan baris
        // fokus bergetar naik-turun tiap langkah fold.
        // Sekarang dikompensasi di pass layout yang sama,
        // sebelum digambar: baris fokus diam persis.
        lyricsBox.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, orr, ob) -> {
                    if (panelMode != MODE_LYRICS || panelAnimating
                            || lyricFocusEl == null
                            || lyricFocusTop < 0
                            || System.currentTimeMillis()
                                    - lyricsUserScrollAt <= 4000) {
                        return;
                    }
                    int top = lyricFocusEl.getTop();
                    if (top != lyricFocusTop) {
                        int delta = top - lyricFocusTop;
                        lyricScrollPos += delta;
                        if (lyricScrollPos < 0) lyricScrollPos = 0;
                        if (lyricScrollAnimActive) {
                            // Kompensasi fold di frame yang sama
                            // juga selama animasi: tanpa ini
                            // frame tergambar bergeser lalu frame
                            // berikut melompat balik (sawtooth
                            // patah-patah interlude->bait).
                            lyricScrollAnimFrom += delta;
                            lyricScrollAnimTo += delta;
                            lyricScrollAnimTop = top;
                        }
                        lyricsScroll.scrollTo(0,
                                Math.round(lyricScrollPos));
                        lyricFocusTop = top;
                    }
                });
        lyricsScroll.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN
                    || e.getAction() == MotionEvent.ACTION_MOVE) {
                lyricsUserScrollAt = System.currentTimeMillis();
            }
            return false;
        });
        FrameLayout.LayoutParams lsLp = matchParent();
        // Kompensasi bleed panelContent di atas: x dan lebar
        // scroll (dan teks lirik) persis seperti sebelumnya.
        lsLp.leftMargin = dp(8);
        lsLp.rightMargin = dp(8);
        panelContent.addView(lyricsScroll, lsLp);

        // Queue: header + sub + scrolling rows filling to the scrubber.
        queueBox = new LinearLayout(this);
        queueBox.setOrientation(LinearLayout.VERTICAL);
        queueBox.setVisibility(View.GONE);
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        trLp.topMargin = dp(16);
        TextView qTitle = text("Antrean", 22, true, Color.WHITE);
        titleRow.addView(qTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        queuePick = text("Pilih", 15.5f, false, argb(0.85f));
        queuePick.setPadding(dp(8), dp(12), dp(8), dp(12));
        queuePick.setContentDescription("Pilih lagu antrean");
        queuePick.setOnClickListener(v -> {
            queueSelectMode = !queueSelectMode;
            queueSelected.clear();
            queuePick.setText(queueSelectMode ? "Selesai" : "Pilih");
            queuePick.setSelected(queueSelectMode);
            queuePick.setContentDescription(queueSelectMode
                    ? "Selesai memilih lagu antrean"
                    : "Pilih lagu antrean");
            buildQueue(false);
        });
        titleRow.addView(queuePick);
        autoplayPill = buildAutoplayPill();
        titleRow.addView(autoplayPill);
        expandTouchTargets(titleRow, queuePick, autoplayPill);
        queueBox.addView(titleRow, trLp);
        queueSub = text("", 14, false, argb(0.78f));
        queueSub.setSingleLine(true);
        queueSub.setEllipsize(TextUtils.TruncateAt.END);
        queueSub.setClickable(false);
        queueSub.setFocusable(false);
        queueSub.setOnClickListener(v -> {
            if (!queueSelectMode || queueSelected.isEmpty()) return;
            if (PlayerService.queueVersion != queueBuiltVersion) {
                queueSelected.clear();
                queueSelectMode = false;
                queuePick.setText("Pilih");
                toast("Antrean berubah, pilihan dibatalkan");
                buildQueue(false);
                return;
            }
            java.util.List<Integer> at = new ArrayList<>(queueSelected);
            at.sort(java.util.Collections.reverseOrder());
            int removed = 0;
            for (int i : at) {
                if (i == PlayerService.index) continue;
                if (PlayerService.removeQueueItem(i)) removed++;
            }
            queueSelected.clear();
            queueSelectMode = false;
            if (queuePick != null) queuePick.setText("Pilih");
            toast(removed + " lagu dihapus dari antrean");
            buildQueue(false);
        });
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(2);
        subLp.bottomMargin = dp(10);
        queueBox.addView(queueSub, subLp);
        queueScroll = new ScrollView(this);
        queueScroll.setVerticalScrollBarEnabled(false);
        queueScroll.setVerticalFadingEdgeEnabled(true); // v1.5.8
        queueScroll.setFadingEdgeLength(dp(28));
        queueScroll.setFillViewport(true);
        queueRows = new LinearLayout(this);
        queueRows.setOrientation(LinearLayout.VERTICAL);
        queueRows.setPadding(0, 0, 0, dp(24)); // v1.5.8 baris terakhir utuh
        queueScroll.addView(queueRows, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        queueBox.addView(queueScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        FrameLayout.LayoutParams qbLp = matchParent();
        qbLp.leftMargin = dp(14); // kompensasi bleed panelContent
        qbLp.rightMargin = dp(14);
        panelContent.addView(queueBox, qbLp);
    }

    private FrameLayout buildAutoplayPill() {
        FrameLayout pill = new FrameLayout(this);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.HORIZONTAL);
        inner.setGravity(Gravity.CENTER_VERTICAL);
        inner.setPadding(dp(13), dp(7), dp(13), dp(7));
        autoplayIcon = new IconView(this, IconView.INFINITY);
        autoplayIcon.setStrokeWidthUnits(1.9f);
        inner.addView(autoplayIcon, new LinearLayout.LayoutParams(dp(19), dp(19)));
        autoplayLabel = text("Autoplay", 13.5f, true, argb(0.82f));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.leftMargin = dp(6);
        inner.addView(autoplayLabel, llp);
        pill.addView(inner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(10);
        pill.setLayoutParams(lp);
        // Assign BEFORE updateAutoplayPill() below: it dereferences
        // the field. (v1.0.8 crashed on every player open because
        // the assignment happened after this method returned.)
        autoplayPill = pill;
        pill.setOnClickListener(v -> {
            boolean on = !lastAutoplay;
            sendModes(lastShuffle, lastRepeat, on);
            updateAutoplayPill(on);
            toast(on ? "Autoplay aktif" : "Autoplay mati");
        });
        updateAutoplayPill(PlayerService.autoplay);
        return pill;
    }

    private void updateAutoplayPill(boolean on) {
        lastAutoplay = on;
        if (autoplayPill == null || autoplayIcon == null
                || autoplayLabel == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(999));
        bg.setColor(on ? 0xEBFFFFFF : 0x33FFFFFF);
        autoplayPill.setBackground(bg);
        int fg = on ? 0xFF111111 : argb(0.88f);
        autoplayIcon.setIconColor(fg);
        autoplayLabel.setTextColor(fg);
        autoplayPill.setSelected(on);
        autoplayPill.setContentDescription(
                on ? "Autoplay: aktif" : "Autoplay: mati");
    }

    // v1.1.1 (D): Denny asked for the lyric line, seekbar and
    // transport to be raised "biar pas tengah2" (screenshot
    // 19:39 WIB: controls sat low, big empty purple gap between
    // title/lyric and seekbar). Fixed gaps are compressed
    // (preview 38->18, transport 42->22, volume 30->16, actions
    // 26->14, device 18->10) and the remaining slack in cover
    // mode is shared by weighted flex spacers between the rows
    // (weights 0.9 / 1.0 / 1.1 / 0.8 / 1.4 below the device
    // label), so the block rises as one balanced whole on tall
    // screens and simply tightens on short ones. In panel mode
    // lower wraps content and every spacer collapses to 0.
    private void buildLower() {
        int heightDp = Math.round(getResources()
                .getDisplayMetrics().heightPixels / density);
        lower = new LinearLayout(this);
        lower.setOrientation(LinearLayout.VERTICAL);
        lower.setClipChildren(false);
        lower.setClipToPadding(false); // v1.8.6 ROOT angka seekbar kepotong di padding lower (28dp), bukan lebar label
        lower.setPadding(dp(24), 0, dp(24), dp(18));

        metaWrap = new LinearLayout(this);
        metaWrap.setOrientation(LinearLayout.VERTICAL);
        metaWrap.setClipChildren(false);

        // v1.6.7 (Denny contoh disetujui): preview lirik
        // ekspresif DI ATAS judul, ruang tetap 2 baris +
        // backing vocal supaya judul tidak lompat.
        preview = new PreviewLyricView();
        preview.setLine(null, "Menelusuri buku lagu");
        // v1.7.5 (Denny): ruang preview diperbesar supaya
        // romanisasi backing vocal muat, tidak kepotong/
        // dilewati (96dp lama tidak muat 4 baris).
        LinearLayout.LayoutParams prevLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(124));
        prevLp.topMargin = dp(2);
        metaWrap.addView(preview, prevLp);

        // Barisan judul agak diturunin dikit (ruang preview di
        // atasnya); love di atas, titik tiga di bawah, tumpuk
        // kanan glass; TANPA tombol acak di atas.
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout pm = new LinearLayout(this);
        pm.setOrientation(LinearLayout.VERTICAL);
        titleView = text("", 24, true, Color.WHITE);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        artistView = text("", 16, false, argb(0.72f));
        artistView.setSingleLine(true);
        artistView.setEllipsize(TextUtils.TruncateAt.END);
        playingFrom = text("", 13.5f, false, argb(0.62f));
        playingFrom.setSingleLine(true);
        playingFrom.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams pfLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pfLp.topMargin = dp(3);
        pm.addView(titleView);
        pm.addView(artistView);
        pm.addView(playingFrom, pfLp);
        meta.addView(pm, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // v1.6.8: bintang (sama semua tempat) + titik tiga
        // sejajar ke samping, buletan kaca sama besar persis.
        LinearLayout sideBtns = new LinearLayout(this);
        sideBtns.setOrientation(LinearLayout.HORIZONTAL);
        sideBtns.setGravity(Gravity.CENTER_VERTICAL);
        starIcon = new IconView(this, IconView.STAR);
        starBtn = glassButton(starIcon, v -> toggleFavorite());
        starBtn.setContentDescription("Tambah ke favorit");
        starBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(46), dp(46)));
        sideBtns.addView(starBtn);
        dotsIcon = new IconView(this, IconView.DOTS);
        dotsBtn = glassButton(dotsIcon, v -> showSongMenu());
        dotsBtn.setContentDescription("Menu lagu");
        LinearLayout.LayoutParams dotsLp =
                new LinearLayout.LayoutParams(dp(46), dp(46));
        dotsLp.leftMargin = dp(10);
        sideBtns.addView(dotsBtn, dotsLp);
        expandTouchTargets(sideBtns, starBtn, dotsBtn);
        LinearLayout.LayoutParams sideLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sideLp.leftMargin = dp(12);
        meta.addView(sideBtns, sideLp);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = dp(6);
        metaWrap.addView(meta, metaLp);
        // Judul + bintang/titik tiga sejajar vertikal rapi:
        // tengah kedua tombol = tengah blok judul+artis
        // (bukan tengah blok 3 baris termasuk playingFrom,
        // yang membuat tombol turun). Ukuran/bentuk tetap,
        // dihitung dari layout nyata jadi pas di skala
        // font berapa pun.
        meta.addOnLayoutChangeListener((v, l, t, r, b,
                ol, ot, orr, ob) -> {
            float titleCenter = pm.getTop()
                    + (titleView.getTop() + artistView.getBottom()) / 2f;
            float btnCenter = sideBtns.getTop()
                    + sideBtns.getHeight() / 2f;
            float dy = titleCenter - btnCenter;
            if (Math.abs(sideBtns.getTranslationY() - dy) > 0.5f) {
                sideBtns.setTranslationY(dy);
            }
        });
        lower.addView(metaWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        metaWrap.post(() -> {
            if (panelMode == MODE_NONE) metaWrapFullHeight = metaWrap.getHeight();
        });

        lower.addView(flexSpacer(0f));
        // "Lirik oleh X" bergaris bawah kiri atas seekbar;
        // v1.6.7 posisi contoh disetujui: di atas seekbar,
        // tidak terlalu nempel, atas huruf tidak kepotong.
        lyricsSourceChip = new CurvedTextView(this);
        lyricsSourceChip.setText(Lang.t(this, "Lirik oleh \u2026"));
        lyricsSourceChip.setTextSize(14);
        lyricsSourceChip.setTextColor(argb(0.78f));
        lyricsSourceChip.setTypeface(Ui.font(this, 400));
        lyricsSourceChip.setGravity(Gravity.CENTER);
        lyricsSourceChip.setPadding(dp(14), dp(3), dp(14), dp(3)); // v1.8.2 underline chip tidak kepotong arc
        lyricsSourceChip.setIncludeFontPadding(true);
        lyricsSourceChip.setPaintFlags(
                lyricsSourceChip.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        lyricsSourceChip.setVisibility(View.INVISIBLE);
        // v1.8.8 (Denny): Lirik oleh tidak bisa diklik --
        // target sentuh diperbesar + chipRow ikut klik +
        // elevation di atas seekWrap/panel, tidak tertelan.
        // Satu target sentuh bersih: chipRow saja. Teks chip
        // tidak clickable/focusable, jadi sentuhan tidak
        // tertelan anak dan listener baris tidak dilewati.
        lyricsSourceChip.setClickable(false);
        lyricsSourceChip.setFocusable(false);
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP); // teks di atas puncak arc yang naik
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
        chipLp.bottomMargin = dp(0); // v1.8.1 seekbar naik
        chipRow.addView(lyricsSourceChip, chipLp);
        // Mode cover: chip tak terlihat tidak boleh menelan
        // sentuhan puncak arc / fokus TalkBack (mega PA#1).
        chipRow.setClickable(false);
        chipRow.setFocusable(false);
        chipRow.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        chipRow.setElevation(dp(32));
        chipRow.setTranslationY(-dp(8)); // naik lagi, seekbar tak geser // di atas seekWrap/panel
        chipRow.setMinimumHeight(dp(36)); // chipRow 36dp terpisah
        chipRowView = chipRow;
        chipRow.setContentDescription("Lirik oleh");
        chipRow.setOnClickListener(v -> {
            if (panelMode == MODE_LYRICS) showLyricsSourcePicker();
        });
        // Akar tidak bisa diklik: seekWrap (margin -26dp)
        // ditambah SESUDAH chipRow dan scrubber full-area
        // menelan sentuhan di atas teks. Tangani DOWN di
        // chipRow sendiri + bringToFront sesudah seekWrap.
        chipRow.setOnTouchListener((v, e) -> {
            if (panelMode != MODE_LYRICS) return false;
            // Buka picker di ACTION_UP, BUKAN DOWN: dialog yang
            // dibuka saat DOWN menerima ACTION_UP berikutnya dan
            // wrap popup langsung dismiss -- picker terlihat
            // tidak pernah keluar (akar Lirik oleh tak bisa diklik).
            if (e.getActionMasked() == MotionEvent.ACTION_UP
                    && e.getX() >= 0 && e.getX() <= v.getWidth()
                    && e.getY() >= -dp(12)
                    && e.getY() <= v.getHeight() + dp(12)) {
                v.performClick(); // -> showLyricsSourcePicker()
            }
            return true;
        });
        // Wadah tumpuk chip+seekbar: chipRow ditambah
        // SESUDAH seekWrap di FrameLayout supaya sentuhan
        // Lirik oleh di depan. JANGAN bringToFront di
        // LinearLayout lower -- itu mengubah URUTAN layout
        // (seekbar naik menimpa Playing from, Lirik oleh
        // turun ke bawah seekbar, v1.9.5 berantakan).
        // Geometri sama persis: wadah 64dp = chip 36 +
        // seek 54 - overlap 26; seek topMargin 10dp.
        FrameLayout chipSeek = new FrameLayout(this);
        chipSeek.setClipChildren(false);
        chipSeek.setClipToPadding(false);

        // Seekbar melengkung (arc) + waktu di kedua ujungnya.
        FrameLayout seekWrap = new FrameLayout(this);
        seekWrap.setClipChildren(false); // v1.8.2 waktu miring utuh
        seekWrap.setClipToPadding(false);
        scrubber = new ScrubberView(this, 6.2f, 0.62f, 0.95f); // tebal+terang arc sama mock (alpha rendah bikin arc tipis di HP)
        scrubber.setArc(true);
        scrubber.setContentDescription("Posisi lagu");
        seekWrap.addView(scrubber, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        tCur = text("0:00", 12, false, argb(0.72f));
        tRem = text("-0:00", 12, false, argb(0.72f));
        // v1.8.2 (Denny foto): waktu miring sejajar ujung
        // arc yang dipotong sedikit, pusat label persis di
        // y ujung arc (20dp), tidak tertindih/kepotong.
        tCur.setGravity(Gravity.CENTER);
        tRem.setGravity(Gravity.CENTER);
        // v1.8.3 (Denny foto 1000443570_78): angka waktu
        // direnggangkan lagi -- label digeser keluar 16dp
        // ke area padding lower (pusat 44->28dp dan
        // 349->365dp di layar 393dp, rentang +32dp) +
        // letter-spacing tipis; arc, lengkung, y label,
        // rotasi dan tata letak seekbar persis foto.
        tCur.setLetterSpacing(0.03f);
        tRem.setLetterSpacing(0.03f);
        // v1.8.5 (Denny foto 1000443588_81): angka kepotong
        // pinggir -- lebar 48dp sempit untuk skala font-nya,
        // teks terpotong di batas label sendiri. Lebar 72dp,
        // pusat tetap sama persis mock (38/355dp di layar
        // 393dp), satu baris, tidak kepotong.
        tCur.setSingleLine(true);
        tRem.setSingleLine(true);
        FrameLayout.LayoutParams tcLp = new FrameLayout.LayoutParams(
                dp(72), ViewGroup.LayoutParams.WRAP_CONTENT);
        tcLp.gravity = Gravity.TOP | Gravity.START;
        tcLp.topMargin = dp(31); // angka turun lagi seperti mock (Denny: kurang turun)
        tcLp.leftMargin = dp(-26);
        tCur.setRotation(-20.5f); // garis singgung ujung lengkung
        seekWrap.addView(tCur, tcLp);
        FrameLayout.LayoutParams trmLp = new FrameLayout.LayoutParams(
                dp(72), ViewGroup.LayoutParams.WRAP_CONTENT);
        trmLp.gravity = Gravity.TOP | Gravity.END;
        trmLp.topMargin = dp(31);
        trmLp.rightMargin = dp(-26);
        tRem.setRotation(20.5f);
        seekWrap.addView(tRem, trmLp);
        FrameLayout.LayoutParams seekLp =
                new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54)); // seekWrap 54dp
        // v1.8.1 (Denny, mock disetujui): seekbar naik
        // 12dp total dari v1.8.0 (baris chip 28->19dp +
        // margin -3), transport naik 6dp (spacer bawah
        // seekbar +6), volume tetap (spacer bawah
        // transport +6): transport pas di tengah
        // seekbar-volume, arc peak 3dp di bawah chip
        // (chip tidak kepotong/tertindih seekbar).
        // AUDIT v1.9.1 tidak terlihat: margin -8dp persis
        // dikompensasi spacer +8dp dan chipRow 36dp (chip
        // INVISIBLE di mode cover) tetap mendorong seekbar
        // ~19dp di bawah mock; flex spacer berbobot di
        // bawah tidak menyerap apa pun (lower exact-height,
        // baris tetap sudah memenuhi). Sekarang seekbar
        // naik 18dp lagi menimpa ruang chip kosong, spacer
        // kompensasi menjaga transport/volume persis tetap.
        seekLp.topMargin = dp(10); // 36 chip - 26 overlap
        chipSeek.addView(seekWrap, seekLp);
        chipSeek.addView(chipRow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36)));
        lower.addView(chipSeek, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(64)));
        scrubber.setListener(new ScrubberView.Listener() {
            @Override public void onScrub(float p) {
                if (!scrubbing) {
                    scrubVid = songVid;
                    scrubDurMs = PlayerService.durationMs();
                }
                scrubbing = true;
                int dur = scrubDurMs;
                if (dur <= 0) return;
                int pos = Math.round(p * dur);
                tCur.setText(fmt(pos / 1000));
                tRem.setText(remLabel(dur - pos));
            }
            @Override public void onRelease(float p) {
                scrubbing = false;
                // Scrub lintas lagu / durasi belum diketahui:
                // jangan seek lagu berikut / seek 0 menimpa
                // posisi resume (mega PA#15, mega3#5).
                if (scrubDurMs <= 0
                        || !scrubVid.equals(songVid)) return;
                seekToMs(Math.round(p * scrubDurMs));
            }
            @Override public void onCancel() {
                scrubbing = false;
                lastTimeSec = -1;
                lastRemSec = -1;
            }
        });
        // v1.7.9: spacer berbobot v1.7.8 kolaps (sisa ruang
        // lower cuma ~11dp) jadi perubahan tidak kelihatan.
        // Jarak tetap: transport naik, volume turun, tombol
        // pemutar pas di tengah seekbar-volume.
        lower.addView(fixedSpacer(dp(heightDp < 640 ? 8 : 26))); // kompensasi seekbar naik

        // Transport ikon sekarang; prev/next sama persis mirror.
        LinearLayout transport = new LinearLayout(this);
        transport.setOrientation(LinearLayout.HORIZONTAL);
        transport.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        trLp.topMargin = dp(0); // v1.7.9 transport naik
        prevIcon = new IconView(this, IconView.PREV);
        prevIcon.setIconColor(Color.WHITE);
        FrameLayout prevBtn = transportButton(prevIcon, dp(58), dp(38),
                v -> { bounceTransport(v, -1); prev(); });
        prevBtn.setContentDescription("Lagu sebelumnya");
        int widthDp = Math.round(getResources()
                .getDisplayMetrics().widthPixels / density);
        int btnW = widthDp < 360 ? dp(66) : dp(76);
        transport.addView(prevBtn, new LinearLayout.LayoutParams(btnW, dp(60)));
        playIcon = new IconView(this, IconView.PAUSE);
        playIcon.setIconColor(Color.WHITE);
        spinner = new SpinnerView(this);
        spinner.setVisibility(View.GONE);
        spinner.setContentDescription("Memuat");
        playBtn = new FrameLayout(this);
        playBtn.addView(playIcon, centered(dp(54), dp(54)));
        playBtn.addView(spinner, centered(dp(54), dp(54)));
        playBtn.setContentDescription("Jeda");
        playBtn.setOnClickListener(v -> togglePlay());
        addPressAnimation(playBtn);
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(btnW, dp(60));
        playLp.leftMargin = widthDp < 360 ? dp(10) : dp(30);
        playLp.rightMargin = widthDp < 360 ? dp(10) : dp(30);
        transport.addView(playBtn, playLp);
        nextIcon = new IconView(this, IconView.NEXT);
        nextIcon.setIconColor(Color.WHITE);
        FrameLayout nextBtn = transportButton(nextIcon, dp(58), dp(38),
                v -> { bounceTransport(v, 1); next(); });
        nextBtn.setContentDescription("Lagu berikutnya");
        transport.addView(nextBtn, new LinearLayout.LayoutParams(btnW, dp(60)));
        lower.addView(transport, trLp);
        // v1.7.9: jarak tetap besar di bawah transport =
        // volume bar turun kelihatan, transport di tengah.
        lower.addView(fixedSpacer(dp(heightDp < 640 ? 8 : 26))); // v1.8.2 volume tetap

        // v1.6.8: tulisan audio berkualitas dihilangkan.
        LinearLayout volRow = new LinearLayout(this);
        volRow.setOrientation(LinearLayout.HORIZONTAL);
        volRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams volLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        volLp.topMargin = dp(8); // v1.7.9 volume turun
        volLoIcon = new IconView(this, IconView.SPEAKER_LO);
        volLoIcon.setIconColor(argb(0.85f));
        volRow.addView(volLoIcon, new LinearLayout.LayoutParams(dp(17), dp(17)));
        volumeSlider = new ScrubberView(this, 4, 0.28f, 0.92f);
        LinearLayout.LayoutParams vsLp = new LinearLayout.LayoutParams(0, dp(24), 1f);
        vsLp.leftMargin = dp(12);
        vsLp.rightMargin = dp(12);
        volRow.addView(volumeSlider, vsLp);
        volHiIcon = new IconView(this, IconView.SPEAKER_HI);
        volHiIcon.setIconColor(argb(0.85f));
        volRow.addView(volHiIcon, new LinearLayout.LayoutParams(dp(19), dp(19)));
        volumeSlider.setThumbVisible(false); // tanpa buletan cahaya
        volumeSlider.setContentDescription("Volume");
        volLoIcon.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        volHiIcon.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        lower.addView(volRow, volLp);
        expandTouchTargets(volRow, volumeSlider);
        volumeSlider.setListener(new ScrubberView.Listener() {
            @Override public void onScrub(float p) {
                volumeDragging = true;
                if (audioManager == null) return;
                int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC,
                        Math.round(p * max), 0);
                volumeSlider.setContentDescription("Volume "
                        + Math.round(p * 100) + "%");
            }
            @Override public void onRelease(float p) { volumeDragging = false; }
        });

        // Bottom row Lirik/Acak/Ulangi/Antrean + label.
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER);
        actions.setPadding(dp(2), 0, dp(2), 0);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        actLp.topMargin = dp(4);
        icoLyrics = actionIcon(IconView.LYRICS);
        actLyrics = actionButton(icoLyrics, "Lirik", v -> {
            if (panelMode == MODE_LYRICS) closePanel();
            else openPanel(MODE_LYRICS);
        });
        icoShuffle = actionIcon(IconView.SHUFFLE);
        actShuffle = actionButton(icoShuffle, "Acak", v -> {
            boolean on = !lastShuffle;
            sendModes(on, lastRepeat, lastAutoplay);
            updateModeButtons(on, lastRepeat);
            toast(on ? "Acak aktif" : "Acak mati");
        });
        icoRepeat = actionIcon(IconView.REPEAT);
        actRepeat = actionButton(icoRepeat, "Ulangi", v -> {
            int rep = (lastRepeat + 1) % 3;
            sendModes(lastShuffle, rep, lastAutoplay);
            updateModeButtons(lastShuffle, rep);
            toast(rep == 0 ? "Ulangi mati" : rep == 1
                    ? "Ulangi semua" : "Ulangi lagu ini");
        });
        repeatOne = text("1", 11, true, Color.WHITE);
        repeatOne.setVisibility(View.GONE);
        FrameLayout.LayoutParams r1Lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        r1Lp.gravity = Gravity.TOP | Gravity.END;
        r1Lp.topMargin = dp(3);
        r1Lp.rightMargin = dp(10);
        actRepeat.addView(repeatOne, r1Lp);
        icoQueue = actionIcon(IconView.QUEUE);
        actQueue = actionButton(icoQueue, "Antrean", v -> {
            if (panelMode == MODE_QUEUE) closePanel();
            else openPanel(MODE_QUEUE);
        });
        actions.addView(actLyrics, actionLp(true));
        actions.addView(actShuffle, actionLp(false));
        actions.addView(actRepeat, actionLp(false));
        actions.addView(actQueue, actionLp(false));
        lower.addView(flexSpacer(0.15f));
        lower.addView(actions, actLp);

        deviceView = text("Denny's Phone", 13.5f, false, argb(0.62f));
        deviceView.setGravity(Gravity.CENTER);
        deviceView.setSingleLine(true);
        deviceView.setEllipsize(TextUtils.TruncateAt.END);
        deviceView.setPadding(dp(16), dp(7), dp(16), dp(11)); // v1.8.5 Denny: bawah seperti kepotong, naik 4dp
        deviceView.setContentDescription(
                "Pilih keluaran audio: Denny's Phone");
        deviceView.setOnClickListener(v -> showAudioOutput());
        LinearLayout.LayoutParams devLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lower.addView(flexSpacer(0.15f));
        lower.addView(deviceView, devLp);
        lower.addView(flexSpacer(0.15f));
        expandTouchTargets(lower, deviceView);
        applyDynamicColors();
    }

    /** v1.6.7 animasi tombol pemutar prev/next: geser arah
     *  lagu + membal kembali (transform saja). */
    private void bounceTransport(View btn, int dir) {
        btn.animate().cancel();
        btn.setTranslationX(dp(7) * dir);
        // v1.8.0: scale/alpha press ikut kembali, tidak
        // tertinggal menyusut setelah ditekan.
        btn.animate().translationX(0f).scaleX(1f).scaleY(1f)
                .alpha(1f).setDuration(Ui.animMs(this, 320))
                .setInterpolator(new OvershootInterpolator(2.2f))
                .start();
    }

    private View fixedSpacer(int h) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h));
        return v;
    }

    /** Weighted slack distributor for the lower block (D). */
    private View flexSpacer(float weight) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, weight));
        flexSpacers.add(v); // v1.6.4
        flexSpacerWeights.add(weight);
        return v;
    }

    /**
     * v1.6.4 (Denny): animasi pemutar hilang/timbul terasa
     * aneh. Akarnya tinggi lower dianimasikan (v1.6.2) tapi
     * spacer berbobot di dalamnya ikut menyusut/melar, jadi
     * baris seekbar/transport/ikon saling merapat lalu
     * merenggang (kontrol seperti diremas), ditambah
     * translationY 36dp = gerak ganda. Sekarang spacer
     * dibekukan pada tinggi saat itu juga selama animasi:
     * jarak antar baris tetap persis, blok kontrol meluncur
     * turun/naik utuh mengikuti tepi atas lower yang bergerak
     * (bawahnya keluar/masuk layar), hanya fade menemani.
     * Spacer dikembalikan berbobot saat kontrol mendarat
     * tampil / reset, supaya mode cover tetap fleksibel.
     */
    private void freezeSpacers() {
        if (spacersFrozen) return;
        spacersFrozen = true;
        for (View v : flexSpacers) {
            LinearLayout.LayoutParams lp =
                    (LinearLayout.LayoutParams) v.getLayoutParams();
            lp.height = v.getHeight();
            lp.weight = 0f;
            v.setLayoutParams(lp);
        }
    }

    private void restoreSpacers() {
        if (!spacersFrozen) return;
        spacersFrozen = false;
        for (int i = 0; i < flexSpacers.size(); i++) {
            View v = flexSpacers.get(i);
            LinearLayout.LayoutParams lp =
                    (LinearLayout.LayoutParams) v.getLayoutParams();
            lp.height = 0;
            lp.weight = flexSpacerWeights.get(i);
            v.setLayoutParams(lp);
        }
    }

    /**
     * Cover-mode height of the lower block: ~56.5% of the screen,
     * never below the fixed rows + bottom inset (short screens
     * just tighten the spacers to 0, nothing clips), and never so
     * tall that the cover stage drops under ~260dp on tall ones.
     * Fixed rows sum to ~381dp + insetBottom; the 393dp floor
     * leaves ~12dp of buffer for larger font scales.
     */
    private int lowerHeightForNone() {
        int contentH = content != null ? content.getHeight() : 0;
        if (contentH <= 0) {
            contentH = getResources().getDisplayMetrics().heightPixels;
        }
        // v1.7.7 (Denny): cover full 1:1 tidak kepotong --
        // stage setinggi lebar layar, judul+lirik turun di
        // bawahnya. Lower = sisa layar; baris tetap dipadatkan
        // (seek/transport/ikon) supaya muat tanpa kepotong.
        int width = getResources().getDisplayMetrics().widthPixels;
        // v1.8.0 (Denny: tata letak tidak berubah dari mock,
        // cover tidak 1:1): lantai dp(500)+inset lama membuat
        // stage = layar-500-inset, LEBIH PENDEK dari lebar
        // layar, jadi coverH=min(lebar,stage) selalu kepotong
        // bawah dan geometri mock tidak pernah terjadi.
        // Sekarang lower = sisa layar persis (stage = lebar,
        // cover 1:1 utuh). Baris tetap ~dp(495)+inset; bila
        // lower lebih pendek, meta (preview lirik) naik
        // menimpa zona fade bawah cover sebesar defisitnya
        // (maks 72dp) seperti mock -- judul/seekbar/transport/
        // volume naik kelihatan, tidak ada yang kepotong.
        int lower = Math.max(dp(320), contentH - width);
        int fixed = dp(515) + insetBottom; // v1.8.5 device padding bawah +4
        metaOverlapPx = Math.max(0,
                Math.min(dp(72), fixed - lower));
        return lower;
    }

    /**
     * Exact panel-mode lower height: measure lower once with
     * metaWrap gone (weighted spacers measure 0 under an
     * unspecified height), so the animated explicit height lands
     * exactly on the wrap-content height and auto-hide show/hide
     * never jumps by an estimate error. Falls back to the fixed
     * rows sum (~270dp + insetBottom, +8dp font-scale buffer).
     */
    private int cachedPanelLowerH = 0;
    private int cachedPanelLowerKey = -1;

    private int lowerHeightForPanel() {
        // Denny 2026-12-26: letak kontrol mode lirik/antrean
        // disamakan PERSIS halaman pemutar cover. Geometri
        // lower dibekukan: tinggi lower + ruang metaWrap sama
        // di semua mode, jadi chip/seekbar/transport/volume/
        // ikon/device tidak bergeser dan tidak kepotong.
        // Cara lama (meta height 0 + lower menyusut) membuat
        // chipSeek menempel tepi atas lower; chipRow yang
        // digeser naik 8dp sebagian keluar bounds lower ke
        // area scroll lirik, sehingga ketukan tengah teks
        // "Lirik oleh" mengenai lirik, bukan chip.
        return lowerHeightForNone();
    }

    /** Panel lirik/antrean memanjang melewati stage tepat
     *  sampai tepi atas chipSeek (mengisi ruang meta yang
     *  tak terlihat), tanpa menggeser kontrol sedikit pun.
     *  Bawah panel = atas chipSeek, jadi panel tidak pernah
     *  menimpa/menelan sentuhan "Lirik oleh". */
    /** Tinggi panel saat kontrol tampil: bawah panel tepat
     *  di atas chipSeek, tidak menimpa sentuhan Lirik oleh. */
    private int panelHeightShown() {
        int stageH = stage != null && stage.getHeight() > 0
                ? stage.getHeight()
                : getResources().getDisplayMetrics().widthPixels;
        int meta = metaWrap != null && metaWrap.getHeight() > 0
                ? metaWrap.getHeight() : metaWrapFullHeight;
        lowerHeightForNone(); // segarkan metaOverlapPx
        return stageH + Math.max(0, meta - metaOverlapPx);
    }

    /** Tinggi panel saat kontrol auto-hide: lirik memenuhi
     *  area bawah sampai dekat tepi bawah layar, bukan cuma
     *  setengah. Panel memanjang ke bawah saja; baris yang
     *  sudah tampil tidak bergeser/kepotong. */
    private int panelHeightHidden() {
        int contentH = content != null && content.getHeight() > 0
                ? content.getHeight()
                : getResources().getDisplayMetrics().heightPixels;
        return Math.max(panelHeightShown(),
                contentH - insetBottom - dp(8));
    }

    private void setPanelHeight(int h) {
        if (panel == null) return;
        ViewGroup.LayoutParams lp = panel.getLayoutParams();
        if (lp != null && lp.height != h) {
            lp.height = h;
            panel.setLayoutParams(lp);
        }
    }

    private void applyPanelHeight() {
        if (panel == null || stage == null) return;
        setPanelHeight(lowerHidden && panelMode == MODE_LYRICS
                ? panelHeightHidden() : panelHeightShown());
    }

    private void applyLowerNoneHeight() {
        if (lower == null || panelAnimating || lowerAnimating
                || sheetMorphing) return;
        ViewGroup.LayoutParams lp = lower.getLayoutParams();
        if (lp == null) return;
        int h = lowerHeightForNone();
        if (lp.height != h) {
            lp.height = h;
            lower.setLayoutParams(lp);
        }
        if (metaWrap != null && panelMode == MODE_NONE
                && !panelAnimating) {
            LinearLayout.LayoutParams mlp =
                    (LinearLayout.LayoutParams)
                            metaWrap.getLayoutParams();
            if (mlp != null && mlp.topMargin != -metaOverlapPx) {
                mlp.topMargin = -metaOverlapPx;
                metaWrap.setLayoutParams(mlp);
            }
        }
    }

    /**
     * v1.1.1 (C): smooth press feel for play/pause, next and
     * previous. Touch down scales to 0.88 + alpha 0.72 in 110ms;
     * release/cancel springs back in 260ms with an overshoot
     * interpolator. Transform/alpha only (hardware-accelerated,
     * no relayout, no lag). The listener returns false, so the
     * existing OnClickListener still receives every tap exactly
     * as before; sliding the finger off the button springs back
     * early and the click is dropped by the framework as usual.
     */
    private void addPressAnimation(final View btn) {
        final boolean[] pressed = {false};
        btn.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    pressed[0] = true;
                    v.setPivotX(v.getWidth() / 2f);
                    v.setPivotY(v.getHeight() / 2f);
                    v.animate().cancel();
                    v.animate().scaleX(0.88f).scaleY(0.88f).alpha(0.72f)
                            .setDuration(Ui.animMs(this, 110))
                            .setInterpolator(new DecelerateInterpolator(1.6f))
                            .start();
                    break;
                case MotionEvent.ACTION_MOVE: {
                    int slop = dp(14);
                    boolean inside = e.getX() >= -slop
                            && e.getX() <= v.getWidth() + slop
                            && e.getY() >= -slop
                            && e.getY() <= v.getHeight() + slop;
                    if (pressed[0] && !inside) {
                        pressed[0] = false;
                        springBack(v);
                    }
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (pressed[0]) {
                        pressed[0] = false;
                        springBack(v);
                    }
                    break;
                default:
                    break;
            }
            return false; // never consume: click handling unchanged
        });
    }

    private void springBack(View v) {
        v.animate().cancel();
        v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(Ui.animMs(this, 260))
                .setInterpolator(new OvershootInterpolator(1.8f))
                .start();
    }

    /**
     * Play<->pause icon morph: shrink/fade the old glyph out in
     * 90ms, swap the type at the smallest point, then spring the
     * new glyph back in with a slight overshoot. Token-guarded
     * so a rapid double-toggle can never resurrect a stale glyph.
     */
    private void morphPlayIcon(final boolean playing) {
        if (playIcon == null) return;
        final int target = playing ? IconView.PAUSE : IconView.PLAY;
        final int token = ++playMorphToken;
        playIcon.animate().cancel();
        playIcon.animate().scaleX(0.68f).scaleY(0.68f).alpha(0.2f)
                .setDuration(Ui.animMs(this, 90))
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .withEndAction(() -> {
                    if (token != playMorphToken) return;
                    playIcon.setType(target);
                    playIcon.animate().scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(Ui.animMs(this, 230))
                            .setInterpolator(new OvershootInterpolator(2.0f))
                            .start();
                })
                .start();
    }

    private LinearLayout.LayoutParams actionLp(boolean first) {
        // Empat tombol direnggangkan lagi, tetap di tengah.
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(72), dp(52));
        if (!first) lp.leftMargin = dp(10);
        return lp;
    }

    private IconView actionIcon(int type) {
        IconView iv = new IconView(this, type);
        iv.setStrokeWidthUnits(1.45f); // goresan lebih halus rapi, ukuran tetap
        iv.setIconColor(argb(0.92f));
        return iv;
    }

    private FrameLayout actionButton(IconView icon, String label,
                                     View.OnClickListener click) {
        FrameLayout b = new FrameLayout(this);
        FrameLayout.LayoutParams ilp = centered(dp(32), dp(32)); // ikon diperbesar lagi
        b.addView(icon, ilp);
        // Tanpa tulisan di bawah ikon (mock disetujui);
        // ikon dan posisinya tetap, label jadi deskripsi.
        b.setContentDescription(label);
        b.setOnClickListener(click);
        addPressAnimation(b);
        return b;
    }

    private FrameLayout transportButton(IconView icon, int w, int h,
                                        View.OnClickListener click) {
        FrameLayout b = new FrameLayout(this);
        b.addView(icon, centered(w, h));
        b.setOnClickListener(click);
        addPressAnimation(b);
        return b;
    }

    /** Label + state TalkBack tombol favorit (audit 38). */
    private void updateFavoriteA11y(boolean fav) {
        String label = fav ? "Hapus dari favorit"
                : "Tambah ke favorit";
        if (starBtn != null) {
            starBtn.setContentDescription(label);
            starBtn.setSelected(fav);
        }
        if (panelStarBtn != null) {
            panelStarBtn.setContentDescription(label);
            panelStarBtn.setSelected(fav);
        }
    }

    /**
     * Target sentuh ikon kaca 42/46dp diperluas ke 48dp
     * lewat TouchDelegate TANPA mengubah ukuran visual/
     * layout pemutar yang terkunci (audit 38).
     */
    private void expandTouchTargets(final ViewGroup parent,
                                    final View... views) {
        parent.post(() -> {
            final int min = dp(48);
            final List<Rect> rects = new ArrayList<>();
            for (View v : views) {
                Rect r = new Rect();
                v.getHitRect(r);
                int dx = Math.max(0, (min - r.width()) / 2);
                int dy = Math.max(0, (min - r.height()) / 2);
                r.inset(-dx, -dy);
                rects.add(r);
            }
            if (rects.isEmpty()) return;
            parent.setTouchDelegate(
                    new TouchDelegate(rects.get(0), views[0]) {
                private View target;
                @Override public boolean onTouchEvent(MotionEvent e) {
                    if (e.getActionMasked()
                            == MotionEvent.ACTION_DOWN) {
                        target = null;
                        float best = Float.MAX_VALUE;
                        for (int i = 0; i < views.length; i++) {
                            Rect r = rects.get(i);
                            if (r.contains((int) e.getX(),
                                    (int) e.getY())) {
                                float dx = e.getX() - r.centerX();
                                float dy = e.getY() - r.centerY();
                                float d = dx * dx + dy * dy;
                                if (d < best) {
                                    best = d;
                                    target = views[i];
                                }
                            }
                        }
                        if (target == null) return false;
                    }
                    if (target == null) return false;
                    MotionEvent copy = MotionEvent.obtain(e);
                    copy.offsetLocation(-target.getLeft(),
                            -target.getTop());
                    boolean handled = target.dispatchTouchEvent(copy);
                    copy.recycle();
                    if (e.getActionMasked()
                            == MotionEvent.ACTION_UP
                            || e.getActionMasked()
                                    == MotionEvent.ACTION_CANCEL) {
                        target = null;
                    }
                    return handled;
                }
            });
        });
    }

    private FrameLayout glassButton(IconView icon, View.OnClickListener click) {
        FrameLayout b = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x21FFFFFF);
        bg.setStroke(Math.max(1, dp(1)), 0x33FFFFFF);
        b.setBackground(bg);
        icon.setStrokeWidthUnits(1.7f);
        icon.setIconColor(Color.WHITE);
        b.addView(icon, centered(dp(19), dp(19)));
        b.setOnClickListener(click);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(38)));
        return b;
    }

    private FrameLayout.LayoutParams centered(int w, int h) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.gravity = Gravity.CENTER;
        return lp;
    }

    private FrameLayout.LayoutParams matchParent() {
        return new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private TextView text(String s, float sp, boolean bold, int color) {
        TextView tv = new TextView(this);
        tv.setText(Lang.t(this, s)); // v1.7.6 bahasa semua tempat
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(Ui.font(this, bold ? 700 : 400));
        tv.setIncludeFontPadding(false);
        return tv;
    }

    // ---- lifecycle + polling ---------------------------------------------------

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            refresh();
            handler.postDelayed(this, 250);
        }
    };

    @Override
    protected void onResume() {
        String romMode = SettingsActivity.romanisationMode(this);
        super.onResume();
        resumed = true;
        applyKeepScreen();
        applyLyricFontIfChanged(); // font lirik dari Pengaturan
        applyLyricPrefsIfChanged(romMode);
        // P4: hemat data / jaringan berubah selagi di
        // Pengaturan: motion berhenti di seluler, jalan
        // lagi di Wi-Fi, tanpa membuka ulang pemutar.
        boolean blocked = AppleArt.motionBlockedByDataSaver(this);
        boolean motionReloaded = false;
        // Beta v1.29.28: cache dihapus -> video cover
        // dan lirik pemutar mencari ulang.
        if (seenCacheGen != AppleArt.cacheGeneration()) {
            seenCacheGen = AppleArt.cacheGeneration();
            stopMotion();
            motionKey = "";
            motionEnrichForVid = "";
            lyrics = null;
            lyricsForVid = "";
            if (song != null && !finishing) {
                loadMotionCover(song);
                motionReloaded = true;
            }
        }
        if (blocked != motionDataSaverBlocked) {
            motionDataSaverBlocked = blocked;
            // Hemat data hanya menahan lookup/unduhan
            // baru di AppleArt; file lokal/migrasi yang
            // sudah ada tetap boleh jalan.
            if (!blocked && song != null && !finishing) {
                loadMotionCover(song);
                motionReloaded = true;
            }
        }
        // Favorit bisa berubah di luar pemutar; cek sekali
        // di sini, bukan tiap poll 250ms (audit 43).
        if (songVid != null && !songVid.isEmpty()) {
            boolean fav = NativeData.isFavorite(this, songVid);
            if (fav != lastFav) {
                lastFav = fav;
                if (starIcon != null) starIcon.setFilled(fav);
                if (panelStarIcon != null) panelStarIcon.setFilled(fav);
                updateFavoriteA11y(fav);
            }
        }
        if (shadeView != null) applyShade(shadeView);
        updateMotionFade(); // v1.8.1 shade overlay ikut tema
        // Cover bergerak mati/hemat data/offline/jeda/panel:
        // jangan hidup lagi sekembalinya dari Pengaturan.
        if (!SettingsActivity.coverMotionEnabled(this)
                || AudioFx.isOfflineMode(this)) {
            stopMotion();
        } else if (motionPlayer != null
                && panelMode == MODE_NONE
                && PlayerService.playing
                && motionForVid.equals(songVid)) {
            // Video selesai disiapkan selagi pemutar di
            // latar: alpha/fade/surface dipulihkan,
            // bukan hanya start (Beta v1.29.29).
            if (motionView != null) {
                motionView.setAlpha(1f);
                if (motionView.isAvailable()) {
                    setMotionSurface(
                            motionView.getSurfaceTexture());
                }
            }
            if (motionFade != null) {
                motionFade.setVisibility(View.VISIBLE);
            }
            try { motionPlayer.start(); } catch (Throwable ignored) {}
        } else if (motionPlayer != null) {
            try { motionPlayer.pause(); } catch (Throwable ignored) {}
        } else if (!motionReloaded && !finishing
                && song != null && songVid != null
                && songVid.equals(song.videoId)) {
            // Beta v1.29.28: kembali ke pemutar tanpa
            // video (lookup kosong/gagal, atau album
            // baru membuktikan file-nya) mencoba lagi;
            // file terbukti album ketemu lewat indeks
            // sebelum jaringan/kunci negatif.
            motionEnrichForVid = "";
            loadMotionCover(song);
        }
        // v1.8.0: resync clock sekembalinya dari background
        // (poll+frame berhenti di onPause, jam basi).
        clockPos = -1;
        handler.removeCallbacks(poll);
        handler.post(poll);
        startLyricFrames();
        // v1.5.8: kontrol yang auto-hide sebelum pause
        // dipulihkan saat kembali ke pemutar lirik.
        if (panelMode == MODE_LYRICS && (lowerHidden || lowerAnimating)) {
            showControls(true);
        }
    }

    @Override
    protected void onPause() {
        Ui.capturePageUnder(this);
        resumed = false;
        if (motionPlayer != null) {
            try { motionPlayer.pause(); } catch (Throwable ignored) {}
        }
        handler.removeCallbacks(poll);
        handler.removeCallbacks(hideControlsRunnable);
        lyricFrameRunning = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        // Audit v1.20-41: dulu tidak ada onDestroy sama
        // sekali; MediaPlayer motion + Surface tidak pernah
        // dilepas saat pemutar ditutup.
        finishing = true;
        lyricFrameRunning = false;
        lyricFrameGen++;
        sheetAnimToken++;
        panelAnimToken++;
        lowerAnimToken++;
        switchPanelToken++;
        playMorphToken++;
        if (sheetAnimator != null) sheetAnimator.cancel();
        if (panelAnimator != null) panelAnimator.cancel();
        if (lowerAnimator != null) lowerAnimator.cancel();
        cancelAnimators(root);
        handler.removeCallbacksAndMessages(null);
        morphDeferred.clear();
        stopMotion();
        super.onDestroy();
    }

    private void cancelAnimators(View v) {
        if (v == null) return;
        try { v.animate().cancel(); } catch (Throwable ignored) {}
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                cancelAnimators(g.getChildAt(i));
            }
        }
    }

    @Override
    public void onBackPressed() {
        // Same as the WebView player: back leaves the panel first.
        if (panelAnimating) return; // v1.8.0 back saat morph panel != keluar pemutar
        if (panelMode != MODE_NONE) closePanel();
        else closeToPrevious();
    }

    /** Gradasi gelap latar blur pemutar: transparan di atas
     *  (cover tajam tidak ikut digelapkan, shade ada di bawah
     *  content), makin gelap ke bawah seperti foto/mock Denny
     *  (blur warna cover memenuhi layar, bawah jauh lebih
     *  gelap). Satu sumber untuk shadeView DAN overlay melt
     *  cover bergerak (backdropMelt) supaya keduanya persis
     *  sama dan tidak ada sambungan di tepi cover. Tema hitam
     *  tetap lebih gelap lagi (v1.7.6). */
    private int[] playerShadeColors() {
        boolean dark = NativeData.isDark(this);
        return dark ? new int[]{0x33000000, 0x73000000, 0xB3000000}
                    : new int[]{0x00000000, 0x29000000, 0x6B000000};
    }

    private void applyShade(View shade) {
        GradientDrawable shadeGrad = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                playerShadeColors());
        shade.setBackground(shadeGrad);
    }

    /**
     * Buka/tutup pemutar persis mock/video Denny
     * (2026-12-28, disetujui "Nah iya benar seperti itu"):
     * latar pemutar berupa sheet transparan selebar layar
     * penuh dengan tepi atas lurus yang naik/turun, cover
     * membesar/menyusut PERSEGI dari thumbnail minibar asli
     * (menyusut maupun tidak, koordinat thumbnail dikirim
     * Main/Detail) tanpa tertekan, judul/kontrol ikut
     * naik/turun menimpa bottom bar lalu memudar, halaman
     * di belakang sedikit mengabu, minibar/bottom bar tetap
     * terlihat tembus selama transisi. Buka 440ms, tutup
     * 900ms seperti mock. Layout akhir tidak berubah:
     * semua hanya transform/alpha anak sheet, mendarat
     * identitas persis.
     */
    private void prepareSheetMorph(boolean captureBase,
            int screenW, int screenH) {
        if (captureBase) {
            morphBaseBgAAlpha = bgA.getAlpha();
            morphBaseBgBAlpha = bgB.getAlpha();
            morphBaseShadeAlpha = shadeView.getAlpha();
            morphBaseLowerAlpha = lower.getAlpha();
            morphBasePanelAlpha = panel.getAlpha();
        }
        bgA.animate().cancel();
        bgB.animate().cancel();
        lowerAnimToken++;
        if (lowerAnimator != null) lowerAnimator.cancel();
        lowerAnimating = false;
        handler.removeCallbacks(hideControlsRunnable);
        panelContent.animate().cancel();
        sheet.setPivotX(0f);
        sheet.setPivotY(0f);
        sheet.setScaleX(1f);
        sheet.setScaleY(1f);
        sheet.setTranslationX(0f);
        sheet.setTranslationY(0f);
        sheet.setAlpha(1f);
        sheet.setClipToOutline(false);
        sheet.setMorphRadius(0f);
        sheet.setLayerType(View.LAYER_TYPE_NONE, null);
        // Transparan: halaman + minibar/bottom bar terlihat
        // tembus sheet selama transisi seperti mock.
        sheet.setBackgroundColor(Color.TRANSPARENT);
        morphDim.setVisibility(View.VISIBLE);
        bgA.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        bgB.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        shadeView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        if (motionView != null) {
            motionView.animate().cancel();
            motionView.setAlpha(0f);
        }
        if (motionFade != null) {
            motionFade.setVisibility(View.INVISIBLE);
        }
        if (spinner != null) spinner.setVisibility(View.GONE);
        if (scrubber != null) scrubber.setEqPaused(true);
        morphCoverVisualRadius = -1f;
        // Morph panel lirik menimpa outline provider
        // flyCover; pasang lagi provider cover morph ini.
        android.view.ViewOutlineProvider coverOutline =
                new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v,
                    android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(),
                        Math.max(0f, morphCoverLocalRadius));
            }
        };
        bigCover.setOutlineProvider(coverOutline);
        flyCover.setOutlineProvider(coverOutline);
        if (panelMode == MODE_NONE) {
            bigCover.setVisibility(View.VISIBLE);
            bigCover.setPivotX(0f);
            bigCover.setPivotY(0f);
            bigCover.setRadius(0f);
            bigCover.setClipToOutline(true);
            bigCover.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            if (rawCover != null && !rawCover.isRecycled()) {
                // Klon cover solid (tanpa fade bawah) yang
                // membesar dari thumbnail; crossfade ke
                // bigCover ber-fade hanya di 8% terakhir.
                flyCover.setBlendBitmaps(null, null);
                flyCover.setImageBitmap(rawCover);
                flyCover.setBackgroundColor(Color.TRANSPARENT);
                flyCover.setRadius(0f);
                flyCover.setClipToOutline(true);
                flyCover.setLayerType(
                        View.LAYER_TYPE_HARDWARE, null);
                FrameLayout.LayoutParams flp =
                        (FrameLayout.LayoutParams)
                                flyCover.getLayoutParams();
                flp.leftMargin = 0;
                flp.topMargin = 0;
                flp.width = screenW;
                flp.height = screenW;
                flyCover.setLayoutParams(flp);
                flyCover.setPivotX(0f);
                flyCover.setPivotY(0f);
                flyCover.setVisibility(View.VISIBLE);
            } else {
                flyCover.setVisibility(View.GONE);
            }
        } else {
            flyCover.setVisibility(View.GONE);
        }
    }

    private void resetSheetMorph() {
        sheet.setClipToOutline(false);
        sheet.setMorphRadius(0f);
        sheet.setTranslationX(0f);
        sheet.setTranslationY(0f);
        sheet.setScaleX(1f);
        sheet.setScaleY(1f);
        sheet.setAlpha(1f);
        sheet.setLayerType(View.LAYER_TYPE_NONE, null);
        sheet.setBackgroundColor(motionFadeColor);
        morphDim.setAlpha(0f);
        morphDim.setVisibility(View.GONE);
        bgA.setTranslationY(0f);
        bgB.setTranslationY(0f);
        shadeView.setTranslationY(0f);
        bgA.setAlpha(bgAFront ? 1f : 0f);
        bgB.setAlpha(bgAFront ? 0f : 1f);
        shadeView.setAlpha(1f);
        bgA.setLayerType(View.LAYER_TYPE_NONE, null);
        bgB.setLayerType(View.LAYER_TYPE_NONE, null);
        shadeView.setLayerType(View.LAYER_TYPE_NONE, null);
        lower.setTranslationX(0f);
        lower.setTranslationY(0f);
        if (panelMode == MODE_NONE) lower.setAlpha(1f);
        panel.setTranslationX(0f);
        panel.setTranslationY(0f);
        panel.setAlpha(morphBasePanelAlpha);
        bigCover.setScaleX(1f);
        bigCover.setScaleY(1f);
        bigCover.setTranslationX(0f);
        bigCover.setTranslationY(0f);
        bigCover.setAlpha(1f);
        bigCover.setClipToOutline(false);
        bigCover.setLayerType(View.LAYER_TYPE_NONE, null);
        flyCover.setVisibility(View.GONE);
        flyCover.setAlpha(1f);
        flyCover.setScaleX(1f);
        flyCover.setScaleY(1f);
        flyCover.setTranslationX(0f);
        flyCover.setTranslationY(0f);
        flyCover.setClipToOutline(false);
        flyCover.setLayerType(View.LAYER_TYPE_NONE, null);
        if (motionFade != null && motionPlayer != null
                && panelMode == MODE_NONE) {
            motionFade.setVisibility(View.VISIBLE);
        }
    }

    private void morphSheet(boolean open, Runnable end) {
        final int token = ++sheetAnimToken;
        if (sheetAnimator != null) sheetAnimator.cancel();
        sheet.animate().cancel();
        final int screenW =
                getResources().getDisplayMetrics().widthPixels;
        final int screenH =
                getResources().getDisplayMetrics().heightPixels;
        FrameLayout.LayoutParams slp =
                (FrameLayout.LayoutParams) sheet.getLayoutParams();
        if (slp.width != ViewGroup.LayoutParams.MATCH_PARENT
                || slp.height != ViewGroup.LayoutParams.MATCH_PARENT
                || slp.leftMargin != 0 || slp.rightMargin != 0
                || slp.bottomMargin != 0
                || slp.gravity != Gravity.TOP) {
            slp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            slp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            slp.leftMargin = 0;
            slp.rightMargin = 0;
            slp.bottomMargin = 0;
            slp.gravity = Gravity.TOP;
            sheet.setLayoutParams(slp);
        }
        final boolean wasMorphing = sheetMorphing;
        sheetMorphing = true;
        prepareSheetMorph(!wasMorphing, screenW, screenH);
        // Interupsi buka/tutup/swipe-down mulai dari posisi
        // berjalan, bukan restart dari ujung.
        final float from = wasMorphing ? sheetFraction
                : open ? 0f : 1f;
        final float to = open ? 1f : 0f;
        sheetFraction = from;
        applySheetFraction(from, screenW, screenH);
        sheet.setVisibility(View.VISIBLE);
        sheetAnimator = ValueAnimator.ofFloat(from, to);
        // Durasi mock: buka 440ms, tutup 900ms, sebanding
        // jarak yang tersisa bila terinterupsi/drag.
        sheetAnimator.setDuration(Math.max(open ? 120 : 180,
                Math.round((open ? 440 : 900)
                        * Math.abs(to - from))));
        sheetAnimator.setInterpolator(new PathInterpolator(
                0.25f, 0.1f, 0.25f, 1f));
        sheetAnimator.addUpdateListener(a -> {
            if (token != sheetAnimToken) return;
            sheetFraction = (Float) a.getAnimatedValue();
            applySheetFraction(sheetFraction, screenW, screenH);
        });
        sheetAnimator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) {
                if (token != sheetAnimToken) return;
                sheetMorphing = false;
                if (scrubber != null) scrubber.setEqPaused(false);
                if (open) {
                    // Mendarat persis full-screen identitas;
                    // tata letak akhir tidak berubah sama
                    // sekali.
                    resetSheetMorph();
                    if (insetsDirtyDuringMorph) {
                        insetsDirtyDuringMorph = false;
                    }
                    applyInsets();
                    applyLowerNoneHeight();
                    if (spinner != null && lastBuffering) {
                        spinner.setVisibility(View.VISIBLE);
                    }
                    if (!morphDeferred.isEmpty()) {
                        List<Runnable> pending =
                                new ArrayList<>(morphDeferred);
                        morphDeferred.clear();
                        for (Runnable r : pending) {
                            try { r.run(); } catch (Throwable ignored) {}
                        }
                    }
                    if (motionView != null && motionPlayer != null
                            && panelMode == MODE_NONE) {
                        motionView.animate().alpha(1f)
                                .setDuration(250).start();
                    }
                }
                // Tutup: biarkan pada fraksi 0 (cover persis
                // di thumbnail minibar, latar/kontrol sudah
                // memudar) lalu finish di frame yang sama.
                if (end != null) end.run();
            }
        });
        // Mulai frame berikutnya: layout pertama selesai
        // sebelum jam animator jalan, frame pertama tidak
        // loncat.
        sheet.postOnAnimation(() -> {
            if (token != sheetAnimToken) return;
            applySheetFraction(from, screenW, screenH);
            sheet.postOnAnimation(() -> {
                if (token == sheetAnimToken) sheetAnimator.start();
            });
        });
    }

    /**
     * Satu-satunya penulis transform selama morph dan
     * swipe-down. Fraksi 0 = cover persis thumbnail
     * minibar asli (menyusut maupun tidak), sheet
     * transparan tepi atas di minibar, kontrol di bawah
     * layar dan memudar. Fraksi 1 = pemutar penuh
     * identitas. Hanya transform/alpha anak sheet.
     */
    private void applySheetFraction(float f, int screenW,
            int screenH) {
        if (Float.isNaN(f) || Float.isInfinite(f)) f = 1f;
        float e = Math.max(0f, Math.min(1f, f));
        // Koordinat mini dari layar -> lokal root (split-screen
        // separuh bawah morph tidak meleset, sapuan2 F5).
        int rootOffX = 0, rootOffY = 0;
        if (root != null) {
            int[] rl = new int[2];
            root.getLocationOnScreen(rl);
            rootOffX = rl[0];
            rootOffY = rl[1];
        }
        int mTop = miniRect.height() > 0 ? miniRect.top - rootOffY
                : screenH - insetBottom - dp(140);
        // Thumbnail asli; fallback dari bounds minibar.
        float thumbL, thumbT, thumbW;
        if (miniCoverRect.width() > 0) {
            thumbL = miniCoverRect.left - rootOffX;
            thumbT = miniCoverRect.top - rootOffY;
            thumbW = miniCoverRect.width();
        } else if (miniRect.width() > 0) {
            thumbW = dp(36);
            thumbL = miniRect.left - rootOffX + dp(14);
            thumbT = miniRect.top - rootOffY
                    + (miniRect.height() - thumbW) / 2f;
        } else {
            thumbW = dp(36);
            thumbL = dp(30);
            thumbT = screenH - insetBottom - dp(129);
        }
        // Sheet latar: tepi atas lurus naik dari minibar,
        // transparan lalu makin opak seperti mock/video.
        float sheetTop = mTop
                * (1f - (float) Math.pow(e, 0.65));
        float bgAlpha = (0.30f + 0.70f
                * (float) Math.pow(e, 1.35))
                * Math.min(1f, e / 0.06f);
        // bgImageView overscale 1,18 dari tengah: kompensasi
        // supaya tepi visualnya persis sheetTop.
        float bgTy = sheetTop + 0.09f * screenH
                * Math.min(1f, sheetTop / (0.5f * screenH));
        bgA.setTranslationY(bgTy);
        bgB.setTranslationY(bgTy);
        shadeView.setTranslationY(sheetTop);
        bgA.setAlpha(morphBaseBgAAlpha * bgAlpha);
        bgB.setAlpha(morphBaseBgBAlpha * bgAlpha);
        shadeView.setAlpha(morphBaseShadeAlpha * bgAlpha);
        // Halaman di belakang sedikit mengabu di tengah
        // transisi, normal lagi di kedua ujung.
        morphDim.setAlpha(0.18f * (float) Math.pow(
                Math.sin(Math.PI * e), 0.7));
        // Cover persegi dari thumbnail ke full-bleed,
        // skala uniform (tidak tertekan), tepi kiri
        // bergerak dari thumbnail ke tepi layar.
        float ce = (float) Math.pow(e, 0.92);
        float scale = thumbW / screenW
                + (1f - thumbW / screenW) * ce;
        float coverTx = thumbL * (1f - ce);
        float coverTy = thumbT * (1f - ce);
        // Radius thumbnail (bulat saat menyusut, kotak
        // kecil saat normal) hilang ke 0 di layar penuh;
        // dikuantisasi 1dp visual supaya outline tidak
        // diinvalidate tiap frame.
        float thumbDp = thumbW / density;
        float thumbRadius = Math.max(dp(8), Math.min(
                thumbW / 2f, dp(80 - 2 * thumbDp)));
        float visualRadius = Math.round(
                thumbRadius * (1f - ce) / density) * density;
        if (Math.abs(visualRadius - morphCoverVisualRadius)
                > 0.5f) {
            morphCoverVisualRadius = visualRadius;
            morphCoverLocalRadius = visualRadius
                    / Math.max(0.05f, scale);
            bigCover.invalidateOutline();
            flyCover.invalidateOutline();
        }
        boolean flyOn = panelMode == MODE_NONE
                && flyCover.getVisibility() == View.VISIBLE;
        // Crossfade klon solid -> bigCover ber-fade hanya
        // di 8% terakhir, geometri keduanya sama persis.
        float bigAlpha = flyOn
                ? Math.max(0f, Math.min(1f, (e - 0.92f) / 0.08f))
                : 1f;
        if (panelMode == MODE_NONE) {
            bigCover.setScaleX(scale);
            bigCover.setScaleY(scale);
            bigCover.setTranslationX(coverTx);
            bigCover.setTranslationY(coverTy);
            bigCover.setAlpha(bigAlpha);
            if (flyOn) {
                flyCover.setScaleX(scale);
                flyCover.setScaleY(scale);
                flyCover.setTranslationX(coverTx);
                flyCover.setTranslationY(coverTy);
                flyCover.setAlpha(1f - bigAlpha);
            }
        }
        // Judul/kontrol ikut turun menimpa bottom bar lalu
        // memudar saat menutup; naik lagi saat membuka.
        float lowerAlpha = morphBaseLowerAlpha
                * Math.max(0f, Math.min(1f, (e - 0.18f) / 0.37f));
        lower.setAlpha(lowerAlpha);
        lower.setTranslationY(0.38f * screenH
                * (float) Math.pow(1f - e, 1.1));
        lower.setTranslationX(-dp(30) * (1f - e) * (1f - e));
        if (panelMode != MODE_NONE) {
            panel.setAlpha(morphBasePanelAlpha
                    * Math.min(1f, e / 0.65f));
            panel.setTranslationY(0.16f * screenH * (1f - e));
            panel.setTranslationX(-dp(18) * (1f - e) * (1f - e));
        }
    }

    private void closeToPrevious() {
        if (finishing || panelAnimating) return;
        finishing = true;
        // v1.3.0 (Denny video): shrink back into the mini bar
        // instead of fading out.
        if (sheet == null || PlayerService.currentSong() == null) {
            finish();
            overridePendingTransition(0, 0);
            return;
        }
        morphSheet(false, () -> {
            finish();
            overridePendingTransition(0, 0);
        });
    }

    private void refresh() {
        InnerTube.Song cur = PlayerService.currentSong();
        if (cur == null) {
            if (!finishing) closeToPrevious();
            return;
        }
        // No poll work mid sheet-morph: scrubber/text updates
        // would repaint the full-screen hardware layer.
        if (sheetMorphing) {
            // v1.8.0: target clock tetap diperbarui selama
            // morph (tanpa repaint) -- dulu jam membeku
            // 340-420ms lalu kata tertinggal berdetik-detik.
            int p0 = PlayerService.positionMs();
            if (!(p0 == 0 && clockPos > 3000
                    && PlayerService.buffering)) {
                clockTargetPos = p0;
                clockTargetAt = SystemClock.elapsedRealtime();
            }
            return;
        }
        if (!cur.videoId.equals(songVid)) onSongChanged(cur, false);
        else {
            song = cur;
            // Duplikat videoId sama / metadata berubah tanpa
            // ganti videoId: judul/artis/album/panel jangan
            // basi (sapuan3 G6, mega4#10 terkoreksi mega5).
            String sig = nz(cur.title) + "|" + nz(cur.artist)
                    + "|" + nz(cur.album) + "|"
                    + nz(cur.albumId) + "|" + cur.explicit
                    + "|" + nz(cur.albumArtist) + "|"
                    + nz(cur.albumMeta)
                    + "|" + PlayerService.index;
            if (!sig.equals(metaSig)) {
                boolean indexMoved = lastIndexSeen >= 0
                        && PlayerService.index != lastIndexSeen;
                metaSig = sig;
                lastIndexSeen = PlayerService.index;
                titleView.setText(cur.title);
                artistView.setText(displayArtist(cur));
                panelTitle.setText(cur.title);
                panelArtist.setText(displayArtist(cur));
                String cleanAlbum = InnerTube.cleanAlbumText(
                        cur.album == null ? "" : cur.album,
                        cur.albumId == null ? "" : cur.albumId);
                playingFrom.setText(cleanAlbum.isEmpty()
                        ? " " : cleanAlbum);
                // Album baru terisi (enrich) walau thumbnail
                // sama: video cover harus dicari ulang.
                if (!cleanAlbum.isEmpty()) {
                    String mk = nz(cur.album) + "|"
                            + (nz(cur.albumArtist).isEmpty()
                                    ? nz(cur.artist)
                                    : nz(cur.albumArtist))
                            + "|" + nz(cur.title) + "|"
                            + nz(cur.albumId) + "|"
                            + cur.explicit + "|"
                            + nz(cur.albumMeta);
                    if (!mk.equals(motionKey)) {
                        loadMotionCover(cur);
                    }
                }
                applyTitleGradient();
                if (indexMoved && panelMode == MODE_QUEUE) {
                    buildQueue(true);
                }
            }
            // Cover bisa berubah tanpa ganti videoId (swap
            // album/audio): latar harus ikut berubah.
            // thumbUrl = regex; jangan dihitung tiap poll.
            if (cur.thumbnail == null
                    ? lastThumbRaw != null
                    : !cur.thumbnail.equals(lastThumbRaw)) {
                lastThumbRaw = cur.thumbnail;
                lastThumb800 = thumbUrl(cur.thumbnail, 800);
            }
            if (!lastThumb800.equals(coverForUrl)) loadCover(cur);
            // Beta v1.29.29: pemutar tetap di depan
            // sementara halaman album di latar baru
            // membuktikan file video-nya: cek file
            // terbukti berkala (tanpa jaringan) supaya
            // langsung ikut, tidak menunggu resume.
            if (motionPlayer == null && resumed
                    && !finishing
                    && SettingsActivity
                            .coverMotionEnabled(this)
                    && !AudioFx.isOfflineMode(this)
                    && SystemClock.elapsedRealtime()
                            - motionProvenCheckAt > 2000) {
                motionProvenCheckAt =
                        SystemClock.elapsedRealtime();
                String proven = AppleArt.provenMotionFile(
                        this, cur.album,
                        nz(cur.albumArtist).isEmpty()
                                ? cur.artist : cur.albumArtist,
                        cur.title, cur.explicit ? 1 : -1,
                        nz(cur.albumId));
                if (!proven.isEmpty()) {
                    motionKey = "";
                    loadMotionCover(cur);
                }
            }
        }

        boolean playing = PlayerService.playing;
        boolean buffering = PlayerService.buffering;
        if (scrubber != null) scrubber.setEqState(playing && !buffering,
                songVid == null ? 0 : songVid.hashCode());
        if (!playStateSynced || playing != lastPlaying
                || buffering != lastBuffering) {
            boolean playingChanged = !playStateSynced
                    || playing != lastPlaying;
            boolean wasPlaying = lastPlaying;
            playStateSynced = true;
            lastPlaying = playing;
            lastBuffering = buffering;
            if (playBtn != null) {
                playBtn.setContentDescription(buffering
                        ? "Memuat" : playing ? "Jeda" : "Putar");
            }
            spinner.setVisibility(buffering ? View.VISIBLE : View.GONE);
            playIcon.setVisibility(buffering ? View.GONE : View.VISIBLE);
            if (buffering || !playingChanged) {
                // No morph behind the spinner / on buffering-only
                // changes: swap instantly and reset any morph state.
                playMorphToken++;
                playIcon.animate().cancel();
                playIcon.setScaleX(1f);
                playIcon.setScaleY(1f);
                playIcon.setAlpha(1f);
                playIcon.setType(playing ? IconView.PAUSE : IconView.PLAY);
            } else {
                morphPlayIcon(playing);
            }
            if (playing != wasPlaying) {
                applyKeepScreen();
                if (motionPlayer != null) {
                    try {
                        if (playing && resumed
                                && panelMode == MODE_NONE) {
                            motionPlayer.start();
                        } else {
                            motionPlayer.pause();
                        }
                    } catch (Throwable ignored) {}
                }
                if (panelMode == MODE_QUEUE && dragRow == null) {
                    buildQueue(false);
                }
            }
        }
        int pos = PlayerService.positionMs();
        int dur = PlayerService.durationMs();
        if (!scrubbing) {
            scrubber.setProgress(dur > 0 ? Math.min(1f, (float) pos / dur) : 0f);
            // setText tiap 250ms memicu layout ulang label
            // miring; hanya saat detiknya berubah.
            int sec = pos / 1000;
            int rem = Math.max(0, dur - pos) / 1000;
            if (sec != lastTimeSec) {
                lastTimeSec = sec;
                tCur.setText(fmt(sec));
            }
            if (rem != lastRemSec) {
                lastRemSec = rem;
                tRem.setText(remLabel(dur - pos));
            }
            scrubber.setContentDescription("Posisi lagu, "
                    + fmt(sec) + " dari " + fmt(dur / 1000));
        }
        // Ketukan cepat: state optimistis jangan ditimpa poll
        // sebelum service menerapkan intent (sapuan3 G13).
        if (SystemClock.elapsedRealtime() - modesSentAt > 800) {
            if (PlayerService.shuffle != lastShuffle
                    || PlayerService.repeat != lastRepeat) {
                lastShuffle = PlayerService.shuffle;
                lastRepeat = PlayerService.repeat;
                updateModeButtons(lastShuffle, lastRepeat);
            }
            if (PlayerService.autoplay != lastAutoplay) {
                lastAutoplay = PlayerService.autoplay;
                updateAutoplayPill(lastAutoplay);
            }
        }
        // Favorit TIDAK dicek tiap poll: isFavorite mem-parse
        // JSON favorit tiap panggilan di main thread.
        // Dicek saat ganti lagu, toggle, dan onResume.
        if (!volumeDragging && audioManager != null) {
            int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int vol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            volumeSlider.setProgress(max > 0 ? (float) vol / max : 0f);
        }
        long nowR = SystemClock.elapsedRealtime();
        if (deviceView != null && PlayerService.instance != null
                && nowR - lastRoutedCheckAt > 2000) {
            lastRoutedCheckAt = nowR;
            String routed = PlayerService.instance.routedDeviceName();
            // Routed kosong: label lama jangan menetap
            // (mega4#12); kembali ke speaker HP.
            String label = routed == null || routed.isEmpty()
                    ? "Denny's Phone" : routed;
            if (!label.equals(deviceView.getText().toString())) {
                deviceView.setText(label);
                deviceView.setContentDescription(
                        "Pilih keluaran audio: " + label);
            }
        }
        updateLyricsProgress(pos, false);
        if (panelMode == MODE_QUEUE && dragRow == null
                && (PlayerService.queueVersion != lastQueueVersion
                    || PlayerService.index != lastQueueIndex)) {
            buildQueue(false);
        }
    }

    private void onSongChanged(InnerTube.Song cur, boolean first) {
        song = cur;
        songVid = cur.videoId;
        lyricOffsetMs = NativeData.lyricOffset(this, songVid);
        clockPos = -1; clockAt = 0;
        titleView.setText(cur.title);
        artistView.setText(displayArtist(cur));
        String from = InnerTube.cleanAlbumText(
                cur.album == null ? "" : cur.album,
                cur.albumId == null ? "" : cur.albumId);
        // Label jujur: field album lagu, bukan sumber antrean
        // yang tidak diketahui pemutar (sapuan5 M17).
        playingFrom.setText(from.isEmpty() ? " " : from);
        metaSig = nz(cur.title) + "|" + nz(cur.artist)
                + "|" + nz(cur.album) + "|" + PlayerService.index;
        lastIndexSeen = PlayerService.index;
        if (!first && root != null) {
            root.announceForAccessibility(cur.title
                    + (displayArtist(cur).isEmpty()
                            ? "" : ", " + displayArtist(cur)));
        }
        applyTitleGradient();
        panelTitle.setText(cur.title);
        panelArtist.setText(displayArtist(cur));
        lastFav = NativeData.isFavorite(this, songVid);
        starIcon.setFilled(lastFav);
        panelStarIcon.setFilled(lastFav);
        updateFavoriteA11y(lastFav);
        activeLine = -1;
        previewIdx = -2;
        lastTimeSec = -1;
        lastRemSec = -1;
        lastThumbRaw = cur.thumbnail;
        lastThumb800 = thumbUrl(cur.thumbnail, 800);
        loadCover(cur);
        // Lyrics load even in cover mode: the preview line needs them.
        lyricsForVid = songVid;
        lyrics = LyricsEngine.cached(this, songVid);
        lyricsOffline = lyrics == null
                && AudioFx.isOfflineMode(this);
        lyricsLoading = lyrics == null && !lyricsOffline;
        updateLyricsSourceChip();
        if (panelMode == MODE_LYRICS || first) {
            renderLyrics();
        } else {
            // Panel closed: drop the previous song's line views so
            // progress updates can never index stale ranges.
            lineViews.clear();
            dotsViews.clear();
        }
        updatePreview(lyricClockPos()); // v1.8.0 clock+offset
        if (lyrics == null && !lyricsOffline) {
            final String vid = songVid;
            LyricsEngine.fetch(this, cur, result ->
                    deferDuringMorph(() -> {
                if (!vid.equals(songVid) || finishing) return;
                lyrics = result;
                lyricsLoading = false;
                if (panelMode == MODE_LYRICS) {
                    renderLyrics();
                } else {
                    lineViews.clear();
                    dotsViews.clear();
                }
                updatePreview(lyricClockPos()); // v1.8.0 clock+offset
                updateLyricsProgress(PlayerService.positionMs(), true);
                updateLyricsSourceChip();
                    }));
        }
        if (panelMode == MODE_QUEUE) buildQueue(true);
    }

    // ---- cover + blurred background (pre-rendered once per song) ---------------

    /** v1.7.1: cover bergerak Apple Music, loop muted, fallback diam. */
    /** Gradasi fade cover bergerak meleleh ke latar (v1.7.4). */
    private void updateMotionFade() {
        if (motionFade == null) return;
        int coverH = motionCoverH > 0 ? motionCoverH : dp(300);
        float edge = coverH / (float) (coverH + dp(56));
        // v1.8.1: overlay bitmap backdrop + shade persis
        // seperti di belakang cover (mask alpha BitChord);
        // warna rata hanya fallback sebelum backdrop siap.
        if (motionBackdrop != null && !motionBackdrop.isRecycled()) {
            motionFade.setBackground(Ui.backdropMelt(motionBackdrop,
                    edge,
                    getResources().getDisplayMetrics().widthPixels,
                    getResources().getDisplayMetrics().heightPixels,
                    playerShadeColors()));
        } else {
            motionFade.setBackground(
                    Ui.meltFade(motionFadeColor, edge));
        }
    }

    private void loadMotionCover(InnerTube.Song cur) {
        String motionArtist = nz(cur.albumArtist).isEmpty()
                ? cur.artist : cur.albumArtist;
        String key = nz(cur.album) + "|" + nz(motionArtist)
                + "|" + nz(cur.title) + "|"
                + nz(cur.albumId) + "|" + cur.explicit
                + "|" + nz(cur.albumMeta);
        // Thumbnail berubah lagu sama: motion exact-release
        // yang sama jangan restart dari awal (mega PA#13).
        if (key.equals(motionKey) && motionPlayer != null
                && cur.videoId.equals(motionForVid)) return;
        motionKey = key;
        stopMotion();
        motionKey = key;
        if (AudioFx.isOfflineMode(this)) {
            motionForVid = cur.videoId;
            AppleArt.recordPlayerMotionGate(this, cur.album,
                    cur.artist, cur.title,
                    cur.explicit ? 1 : -1, nz(cur.albumId),
                    cur.videoId,
                    "mode offline, cover tidak dicari");
            return;
        }
        motionForVid = cur.videoId;
        motionDataSaverBlocked =
                AppleArt.motionBlockedByDataSaver(this);
        final String vid = cur.videoId;
        final int gen = ++motionGen;
        motionErrorRetries = 0;
        // v1.27 (Denny): lagu Dengarkan lagi langsung
        // main tanpa album -> video cover tidak ketemu.
        // Lengkapi album secara ketat di latar, perbarui
        // lagu antrean, lalu picu ulang pencarian cover
        // exact-release. Sekali per lagu; ambigu tidak
        // ditebak (enrichAlbumStrict).
        if (InnerTube.cleanAlbumText(nz(cur.album),
                    nz(cur.albumId)).isEmpty()
                && !vid.equals(motionEnrichForVid)) {
            motionEnrichForVid = vid;
            final InnerTube.Song probe =
                    InnerTube.Song.fromJson(cur.toJson());
            Ui.io(() -> {
                InnerTube.Song filled =
                        LyricsEngine.enrichAlbumStrict(probe);
                if (filled == null
                        || InnerTube.cleanAlbumText(
                                nz(filled.album),
                                nz(filled.albumId)).isEmpty()) {
                    return;
                }
                Ui.main(() -> {
                    if (finishing || !vid.equals(songVid)) return;
                    InnerTube.Song now =
                            PlayerService.currentSong();
                    if (now != null && vid.equals(now.videoId)
                            && InnerTube.cleanAlbumText(
                                    nz(now.album),
                                    nz(now.albumId)).isEmpty()) {
                        now.album = filled.album;
                        now.albumId = filled.albumId;
                        if (now.durationSec <= 0) {
                            now.durationSec = filled.durationSec;
                        }
                    }
                    if (song != null && vid.equals(song.videoId)) {
                        song.album = filled.album;
                        song.albumId = filled.albumId;
                    }
                    playingFrom.setText(filled.album);
                    motionKey = "";
                    loadMotionCover(now != null
                            && vid.equals(now.videoId)
                            ? now : filled);
                });
            });
        }
        AppleArt.motionFileForPlayer(this, cur.album,
                motionArtist, cur.title, nz(cur.albumMeta),
                cur.explicit ? 1 : -1, nz(cur.thumbnail),
                nz(cur.albumId), cur.videoId, resumed,
                url -> {
            if (finishing || url.isEmpty()
                    || gen != motionGen
                    || !vid.equals(motionForVid)) return;
            try {
                // Callback dobel lagu yang sama tidak boleh
                // menimpa player lama tanpa melepasnya.
                stopMotion();
                motionForVid = vid;
                motionPlayer = new MediaPlayer();
                final MediaPlayer mp = motionPlayer;
                mp.setVolume(0f, 0f);
                mp.setLooping(true);
                mp.setDataSource(url);
                mp.setOnPreparedListener(player -> {
                    if (finishing || player != motionPlayer
                            || gen != motionGen
                            || !vid.equals(motionForVid)) return;
                    if (motionView.isAvailable()) {
                        setMotionSurface(
                                motionView.getSurfaceTexture());
                    }
                    // Panel terbuka / Activity pause / lagu
                    // jeda: jangan jalan tak terlihat.
                    if (panelMode == MODE_NONE && resumed
                            && PlayerService.playing) {
                        player.start();
                    }
                    if (motionFade != null && panelMode == MODE_NONE)
                        motionFade.setVisibility(View.VISIBLE);
                    // v1.7.5: selama morph buka/tutup video
                    // ditahan (tidak ter-clip), fade-in setelah
                    // morph selesai di morphSheet.
                    if (!sheetMorphing && resumed
                            && panelMode == MODE_NONE) {
                        motionView.animate().alpha(1f)
                                .setDuration(Ui.animMs(
                                        PlayerActivity.this, 500))
                                .start();
                    }
                });
                mp.setOnErrorListener((player, w, e) -> {
                    if (player != motionPlayer
                            || gen != motionGen) return true;
                    // Error surface sesaat tidak langsung
                    // menghapus file terbukti album:
                    // siapkan ulang file yang sama dua
                    // kali dulu (Beta v1.29.29).
                    if (motionErrorRetries < 2) {
                        motionErrorRetries++;
                        try {
                            player.reset();
                            player.setVolume(0f, 0f);
                            player.setLooping(true);
                            player.setDataSource(url);
                            if (motionView.isAvailable()) {
                                setMotionSurface(motionView
                                        .getSurfaceTexture());
                            }
                            player.prepareAsync();
                            return true;
                        } catch (Throwable ignored) {}
                    }
                    AppleArt.invalidateMotion(url);
                    AppleArt.recordPlayerMotionGate(
                            PlayerActivity.this, cur.album,
                            motionArtist, cur.title,
                            cur.explicit ? 1 : -1,
                            nz(cur.albumId), vid,
                            "file cover gagal diputar,"
                                    + " cache dibuang");
                    stopMotion();
                    return true;
                });
                motionView.setSurfaceTextureListener(
                        new TextureView.SurfaceTextureListener() {
                    @Override public void onSurfaceTextureAvailable(
                            SurfaceTexture st, int w, int h) {
                        if (motionPlayer == mp
                                && gen == motionGen
                                && vid.equals(motionForVid)) {
                            setMotionSurface(st);
                        }
                    }
                    @Override public void onSurfaceTextureSizeChanged(
                            SurfaceTexture st, int w, int h) {}
                    @Override public boolean onSurfaceTextureDestroyed(
                            SurfaceTexture st) {
                        // Lepas Surface kita dan cabut dari
                        // player sebelum tekstur dihancurkan
                        // sistem (return false); dulu return
                        // true tanpa release = bocor tekstur.
                        if (motionPlayer == mp) {
                            try { mp.setSurface(null); }
                            catch (Throwable ignored) {}
                        }
                        releaseMotionSurface();
                        return false;
                    }
                    @Override public void onSurfaceTextureUpdated(
                            SurfaceTexture st) {}
                });
                mp.prepareAsync();
            } catch (Throwable t) {
                stopMotion();
            }
        });
    }

    private void setMotionSurface(SurfaceTexture st) {
        if (st == null || motionPlayer == null) return;
        try {
            Surface next = new Surface(st);
            motionPlayer.setSurface(next);
            if (motionSurface != null) motionSurface.release();
            motionSurface = next;
        } catch (Throwable ignored) {}
    }

    private void releaseMotionSurface() {
        if (motionSurface != null) {
            try { motionSurface.release(); }
            catch (Throwable ignored) {}
            motionSurface = null;
        }
    }

    private void stopMotion() {
        // v1.8.0: overlay fade hanya saat video motion ada;
        // dulu selalu tampil mencuci cover diam 42% bawah.
        if (motionFade != null) motionFade.setVisibility(View.INVISIBLE);
        if (motionView != null) {
            motionView.animate().cancel();
            motionView.setAlpha(0f);
            motionView.setSurfaceTextureListener(null);
        }
        if (motionPlayer != null) {
            try { motionPlayer.setSurface(null); }
            catch (Throwable ignored) {}
            try { motionPlayer.release(); } catch (Throwable ignored) {}
            motionPlayer = null;
        }
        releaseMotionSurface();
        motionForVid = "";
    }

    private void loadCover(InnerTube.Song cur) {
        boolean songChanged = !cur.videoId.equals(coverForVid);
        coverForVid = cur.videoId;
        coverForUrl = thumbUrl(cur.thumbnail, 800);
        loadMotionCover(cur);
        String url = thumbUrl(cur.thumbnail, 800);
        if (url.isEmpty()) {
            // Tanpa thumbnail: warna/backdrop lagu lama jangan
            // diwarisi (mega PA#9).
            dyn1 = 0xFFFF9EC6; dyn2 = 0xFFB388FF;
            motionFadeColor = 0xFF1C1C1E;
            motionBackdrop = null;
            rawCover = null;
            fadedCover = null;
            featheredCover = null;
            featheredFor = null;
            bigCover.setImageBitmap(null);
            smallCover.setImageBitmap(null);
            if (sheet != null) sheet.setBackgroundColor(motionFadeColor);
            updateMotionFade();
            applyDynamicColors();
            crossfadeBg(null);
            return;
        }
        if (songChanged && ImageLoader.peek(url) == null) {
            // Cover baru lambat/gagal: cover lagu lama jangan
            // tertinggal mengaku lagu ini (sapuan3 G5).
            rawCover = null;
            fadedCover = null;
            featheredCover = null;
            featheredFor = null;
            motionBackdrop = null;
            bigCover.setImageBitmap(null);
            smallCover.setImageBitmap(null);
        }
        final String vid = cur.videoId;
        // Cover yang sudah di cache diterapkan SEKARANG,
        // sebelum morph buka: callback async lama tiba di
        // tengah morph lalu ditahan sampai mendarat, jadi
        // yang mengembang sheet gelap kosong = kedip hitam.
        Bitmap cachedCover = ImageLoader.peek(url);
        if (cachedCover != null) {
            applyCoverBitmap(cachedCover, vid);
            return;
        }
        // Bake cover (fade/blur/warna) berat di main thread:
        // jangan di tengah morph buka/tutup.
        ImageLoader.load(url, 800, bmp -> deferDuringMorph(() -> {
            applyCoverBitmap(bmp, vid);
        }));
    }

    private void applyCoverBitmap(Bitmap bmp, String vid) {
            if (!vid.equals(coverForVid) || finishing) return;
            if (bmp == null) {
                if (vid.equals(songVid)) {
                    bigCover.setImageBitmap(null);
                    smallCover.setImageBitmap(null);
                }
                return;
            }
            rawCover = bmp;
            // Warna latar blur bawah cover untuk fade video.
            try {
                Bitmap small = Bitmap.createScaledBitmap(bmp, 24, 24, true);
                long r = 0, g = 0, b = 0; int n = 0;
                for (int y = 14; y < 24; y++) for (int x = 0; x < 24; x++) {
                    int c = small.getPixel(x, y);
                    r += Color.red(c); g += Color.green(c);
                    b += Color.blue(c); n++;
                }
                // blurredBg menggelapkan 0.90x
                motionFadeColor = Color.rgb(
                        (int) (r / n * 0.90f), (int) (g / n * 0.90f),
                        (int) (b / n * 0.90f));
                if (small != bmp) small.recycle();
                updateMotionFade();
            } catch (Throwable ignored) {}
            extractDynamicColors(bmp);
            fadedCover = fadeBottom(bmp);
            bigCover.setImageBitmap(fadedCover);
            smallCover.setImageBitmap(rawCover);
            // Feathered = fade yang sama persis; jangan bake
            // salinan 800px kedua (sapuan3 G48/G53).
            featheredCover = fadedCover;
            featheredFor = bmp;
            motionBackdrop = blurredBg(bmp);
            updateMotionFade();
            crossfadeBg(motionBackdrop);
            if (sheet != null) sheet.setBackgroundColor(motionFadeColor);
    }

    // ---- v1.6.7 warna dinamis dari cover ----
    private static int withAlpha(int c, float a) {
        return Color.argb(Math.round(a * 255), Color.red(c),
                Color.green(c), Color.blue(c));
    }
    private static int lighten(int c, float amt) {
        return Color.rgb(
                Math.round(Color.red(c) + (255 - Color.red(c)) * amt),
                Math.round(Color.green(c) + (255 - Color.green(c)) * amt),
                Math.round(Color.blue(c) + (255 - Color.blue(c)) * amt));
    }
    private static int saturateLight(int c) {
        float[] hsv = new float[3];
        Color.colorToHSV(c, hsv);
        hsv[1] = Math.max(0.45f, Math.min(0.95f, hsv[1] * 1.25f));
        hsv[2] = Math.max(0.72f, Math.min(1f, hsv[2] * 1.15f + 0.18f));
        return Color.HSVToColor(hsv);
    }
    // Kontras non-seekbar (sapuan6 Q11-Q13): warna dinamis
    // disesuaikan terhadap backdrop nyata sampai rasio WCAG
    // tercapai; warna/geometri seekbar tidak disentuh.
    private static double lum(int c) {
        double[] v = {Color.red(c) / 255.0,
                Color.green(c) / 255.0, Color.blue(c) / 255.0};
        for (int i = 0; i < 3; i++) {
            v[i] = v[i] <= 0.03928 ? v[i] / 12.92
                    : Math.pow((v[i] + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2];
    }
    private int contrastSafe(int c, double minRatio) {
        int bg = motionFadeColor;
        // Shade bawah menggelapkan backdrop; pakai campuran
        // konservatif supaya teks tetap terbaca di cover terang.
        bg = Color.rgb((int) (Color.red(bg) * 0.72f),
                (int) (Color.green(bg) * 0.72f),
                (int) (Color.blue(bg) * 0.72f));
        double bgL = lum(bg);
        int out = c;
        for (int i = 0; i < 24; i++) {
            double l = lum(out);
            double ratio = (Math.max(l, bgL) + 0.05)
                    / (Math.min(l, bgL) + 0.05);
            if (ratio >= minRatio) break;
            // Arah menjauhi luminansi latar.
            out = bgL > 0.18 ? darken(out, 0.12f)
                    : lighten(out, 0.12f);
        }
        return out;
    }
    private static int darken(int c, float amt) {
        return Color.rgb(
                Math.round(Color.red(c) * (1f - amt)),
                Math.round(Color.green(c) * (1f - amt)),
                Math.round(Color.blue(c) * (1f - amt)));
    }
    private int fgOnBackdrop(double minRatio) {
        return contrastSafe(Color.WHITE, minRatio);
    }

    /** Dua aksen dari cover: hue jenuh terbanyak + hue jauh
     *  kedua; cover monokrom -> aksen kedua digeser hue. */
    private void extractDynamicColors(Bitmap bmp) {
        try {
            Bitmap small = Bitmap.createScaledBitmap(bmp, 32, 32, true);
            double[] weight = new double[12];
            int[] counts = new int[12];
            long[][] sum = new long[12][3];
            float[] hsv = new float[3];
            for (int y = 0; y < 32; y++) for (int x = 0; x < 32; x++) {
                int c = small.getPixel(x, y);
                Color.colorToHSV(c, hsv);
                if (hsv[1] < 0.18f || hsv[2] < 0.12f) continue;
                int b = ((int) (hsv[0] / 30f)) % 12;
                double w = hsv[1] * (0.35 + hsv[2]);
                weight[b] += w;
                counts[b]++;
                sum[b][0] += Color.red(c); sum[b][1] += Color.green(c);
                sum[b][2] += Color.blue(c);
            }
            int best = -1; double bw = 0;
            for (int i = 0; i < 12; i++)
                if (weight[i] > bw) { bw = weight[i]; best = i; }
            if (best < 0) { dyn1 = 0xFFFF9EC6; dyn2 = 0xFFB388FF; }
            else {
                int n = Math.max(1, (int) Math.round(bw));
                // rata-rata kasar per bucket (bobot ~ jumlah piksel)
                dyn1 = saturateLight(Color.rgb(
                        (int) Math.min(255, sum[best][0] / Math.max(1, counts[best])),
                        (int) Math.min(255, sum[best][1] / Math.max(1, counts[best])),
                        (int) Math.min(255, sum[best][2] / Math.max(1, counts[best]))));
                int second = -1; double sw = 0;
                for (int i = 0; i < 12; i++) {
                    int dist = Math.min(Math.abs(i - best),
                            12 - Math.abs(i - best));
                    if (dist >= 2 && weight[i] > sw) {
                        sw = weight[i]; second = i;
                    }
                }
                if (second >= 0 && sw > bw * 0.12) {
                    int cnt = Math.max(1, counts[second]);
                    dyn2 = saturateLight(Color.rgb(
                            (int) Math.min(255, sum[second][0] / cnt),
                            (int) Math.min(255, sum[second][1] / cnt),
                            (int) Math.min(255, sum[second][2] / cnt)));
                } else {
                    Color.colorToHSV(dyn1, hsv);
                    hsv[0] = (hsv[0] + 55f) % 360f;
                    dyn2 = Color.HSVToColor(hsv);
                }
            }
            if (small != bmp) small.recycle();
        } catch (Throwable ignored) {}
        applyDynamicColors();
    }
    private int countBucket(Bitmap small, int bucket) {
        float[] hsv = new float[3]; int n = 0;
        for (int y = 0; y < small.getHeight(); y++)
            for (int x = 0; x < small.getWidth(); x++) {
                Color.colorToHSV(small.getPixel(x, y), hsv);
                if (hsv[1] < 0.18f || hsv[2] < 0.12f) continue;
                if (((int) (hsv[0] / 30f)) % 12 == bucket) n++;
            }
        return n;
    }
    private void applyTitleGradient() {
        if (titleView == null) return;
        titleView.post(() -> {
            int w = Math.max(1, titleView.getWidth());
            titleView.getPaint().setShader(new LinearGradient(0, 0, w, 0,
                    new int[]{contrastSafe(lighten(dyn1, 0.30f), 3.0),
                            contrastSafe(lighten(dyn2, 0.30f), 3.0)},
                    null, Shader.TileMode.CLAMP));
            titleView.invalidate();
        });
    }
    private void applyDynamicColors() {
        if (titleView == null) return;
        applyTitleGradient();
        artistView.setTextColor(contrastSafe(
                lighten(dyn2, 0.45f), 4.5));
        playingFrom.setTextColor(contrastSafe(
                lighten(dyn1, 0.40f), 4.5));
        if (preview != null) preview.setDynamic(
                contrastSafe(dyn1, 3.0), contrastSafe(dyn2, 3.0));
        if (starIcon != null) starIcon.setIconColor(
                contrastSafe(lighten(dyn1, 0.35f), 3.0));
        if (dotsIcon != null) dotsIcon.setIconColor(
                contrastSafe(lighten(dyn2, 0.35f), 3.0));
        int transportFg = fgOnBackdrop(3.0);
        if (prevIcon != null) prevIcon.setIconColor(transportFg);
        if (nextIcon != null) nextIcon.setIconColor(transportFg);
        if (playIcon != null) playIcon.setIconColor(transportFg);
        if (scrubber != null) scrubber.setColors(dyn1, dyn2);
        if (volumeSlider != null) volumeSlider.setColors(dyn1, dyn2);
        if (tCur != null) tCur.setTextColor(contrastSafe(
                lighten(dyn1, 0.45f), 4.5));
        if (tRem != null) tRem.setTextColor(contrastSafe(
                lighten(dyn2, 0.45f), 4.5));
        if (infoView != null) infoView.setTextColor(contrastSafe(
                lighten(dyn2, 0.40f), 4.5));
        if (deviceView != null) deviceView.setTextColor(contrastSafe(
                lighten(dyn2, 0.40f), 4.5));
        if (volLoIcon != null) volLoIcon.setIconColor(contrastSafe(
                lighten(dyn1, 0.35f), 3.0));
        if (volHiIcon != null) volHiIcon.setIconColor(contrastSafe(
                lighten(dyn2, 0.35f), 3.0));
        for (TextView tv : actionLabels)
            tv.setTextColor(contrastSafe(
                    lighten(dyn2, 0.35f), 4.5));
        if (lyricsSourceChip != null)
            lyricsSourceChip.setTextColor(contrastSafe(
                    lighten(dyn1, 0.45f), 4.5));
        if (panelTitle != null) panelTitle.setTextColor(
                fgOnBackdrop(3.0));
        if (panelArtist != null) panelArtist.setTextColor(
                contrastSafe(lighten(dyn2, 0.45f), 4.5));
        updateActionStates();
    }

    private void crossfadeBg(Bitmap bmp) {
        ImageView back = bgAFront ? bgB : bgA;
        ImageView front = bgAFront ? bgA : bgB;
        // v1.8.2: bg pertama (buka pemutar) langsung opak,
        // fade hanya ganti lagu -- tidak tembus Beranda.
        boolean firstBg = front.getDrawable() == null
                && back.getDrawable() == null;
        back.setImageBitmap(bmp);
        if (firstBg) {
            back.animate().cancel();
            front.animate().cancel();
            back.setAlpha(1f);
            front.setAlpha(0f);
            bgAFront = !bgAFront;
            return;
        }
        back.animate().cancel();
        front.animate().cancel();
        back.setAlpha(0f);
        back.animate().alpha(1f).setDuration(Ui.animMs(this, 320)).start();
        front.animate().alpha(0f).setDuration(Ui.animMs(this, 320)).start();
        bgAFront = !bgAFront;
    }

    /**
     * Bottom alpha fade baked into the bitmap. v1.0.10: same long
     * soft melt as the detail pages (Img.fadeBottom) so the player
     * cover dissolves into the blurred dynamic background exactly
     * like Denny's Jamila reference, no visible boundary.
     */
    private Bitmap fadeBottom(Bitmap src) {
        int w = stage != null ? stage.getWidth() : 0;
        // Tinggi cover dari rumus stage (min lebar/tinggi),
        // bukan bigCover.getHeight() yang bisa basi sesaat
        // setelah layoutParams diubah di listener stage.
        int coverH = stage != null
                ? Math.min(w, stage.getHeight()) : 0;
        float end = coverFadeEnd(src, w, coverH);
        bakedFadeEnd = end;
        return Img.fadeBottom(src, end, true); // v1.7.7 fade pendek
    }

    /**
     * v1.5.7: fraksi tinggi bitmap yang benar-benar terlihat di
     * view cover top-crop (skala penuh lebar, bawah terpotong
     * view). Fade dibake selesai tepat di fraksi ini. Stage
     * belum terlayout -> fallback 0.92, layout pertama akan
     * bake ulang lewat listener stage bila beda >2%.
     */
    private float coverFadeEnd(Bitmap src, int viewW, int viewH) {
        if (src == null || viewW <= 0 || viewH <= 0
                || src.getWidth() <= 0 || src.getHeight() <= 0) {
            return 0.92f;
        }
        float scale = Math.max((float) viewW / src.getWidth(),
                (float) viewH / src.getHeight());
        float visible = viewH / (src.getHeight() * scale);
        return Math.max(0.55f, Math.min(1f, visible)); // v1.8.0 fade selesai di tepi
    }

    /**
     * Cover with all four edges feathered to transparent
     * (bottom longest, like fadeBottom; sides/top shorter),
     * baked once. Used only by the flying morph cover so
     * its boundary melts into the blurred background for
     * the whole animation instead of a hard patah edge,
     * with zero per-frame bitmap redraw.
     */
    private Bitmap featheredCover() {
        if (rawCover == null) return null;
        if (featheredCover != null && featheredFor == rawCover) {
            return featheredCover;
        }
        // v1.4.10: morph cover sama seperti full pemutar --
        // pudar hanya bawah, sisi/atas tegas, tanpa hitam tepi.
        // v1.5.7: lewat fadeBottom() pemutar agar end-fraction
        // fade persis sama bigCover (morph tanpa lompat alpha).
        featheredCover = fadeBottom(rawCover);
        featheredFor = rawCover;
        return featheredCover;
    }

    /** Downscale + box blur, rendered once; never repainted per frame. */
    private Bitmap blurredBg(Bitmap src) {
        // Latar pemutar seperti foto/mock Denny: cover tajam
        // di atas meleleh berkabut (fade alpha 42% bawah
        // cover) ke blur lembut warna cover yang memenuhi
        // layar dan makin gelap ke bawah
        // (playerShadeColors). Akar latar lama terbaca polos
        // rata: downscale 48px + 3x box blur radius 10
        // menghapus semua bentuk/warna cover jadi satu warna
        // rata, shade bawahnya pun tipis. Sekarang 72px + 2x
        // radius 7 (sama Img.blurBg halaman detail): bentuk/
        // warna cover masih terbaca sebagai kabut lembut,
        // bukan rata, tanpa sisa tepi/teks cover. Sedikit
        // lebih jenuh + lebih gelap agar menyatu dengan tepi
        // bawah cover dan teks putih tetap terbaca. Bitmap
        // tetap persegi: pemetaan CENTER_CROP + overscale
        // 1,18 bg ImageView dan Ui.backdropMelt (overlay
        // melt cover bergerak) mengasumsikannya, jadi melt
        // video tetap sejajar tanpa sambungan. Sekali per lagu.
        int size = 72;
        int side = Math.min(src.getWidth(), src.getHeight());
        Bitmap cropped = Bitmap.createBitmap(src,
                (src.getWidth() - side) / 2, (src.getHeight() - side) / 2,
                side, side);
        Bitmap small = Bitmap.createScaledBitmap(cropped, size, size, true);
        if (cropped != src && cropped != small) cropped.recycle();
        Bitmap blurred = boxBlur(small, 7);
        blurred = boxBlur(blurred, 7);
        Bitmap seamed = blurred;
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint();
        android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
        cm.setSaturation(1.15f);
        android.graphics.ColorMatrix dim = new android.graphics.ColorMatrix(
                new float[]{0.88f, 0, 0, 0, 0, 0, 0.88f, 0, 0, 0,
                        0, 0, 0.88f, 0, 0, 0, 0, 0, 1f, 0});
        cm.postConcat(dim);
        p.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
        c.drawBitmap(seamed, 0, 0, p);
        return out;
    }

    private Bitmap boxBlur(Bitmap src, int radius) {
        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int[] tmp = new int[w * h];
        // Horizontal pass.
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, b = 0, n = 0;
                for (int k = -radius; k <= radius; k++) {
                    int xx = Math.max(0, Math.min(w - 1, x + k));
                    int c = px[row + xx];
                    r += Color.red(c); g += Color.green(c); b += Color.blue(c);
                    n++;
                }
                tmp[row + x] = Color.rgb(r / n, g / n, b / n);
            }
        }
        // Vertical pass.
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, b = 0, n = 0;
                for (int k = -radius; k <= radius; k++) {
                    int yy = Math.max(0, Math.min(h - 1, y + k));
                    int c = tmp[yy * w + x];
                    r += Color.red(c); g += Color.green(c); b += Color.blue(c);
                    n++;
                }
                out[y * w + x] = Color.rgb(r / n, g / n, b / n);
            }
        }
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.setPixels(out, 0, w, 0, 0, w, h);
        return bmp;
    }

    static String thumbUrl(String url, int size) {
        if (url == null || url.isEmpty()) return "";
        return url.replaceAll("=w\\d+-h\\d+", "=w" + size + "-h" + size)
                .replaceAll("/w\\d+-h\\d+-", "/w" + size + "-h" + size + "-");
    }

    // ---- lyrics rendering + progress --------------------------------------------

    /**
     * Pre-position the lyrics scroll on the active line while
     * the panel is still invisible, so lines never slide into
     * place (double/jump) after the panel has faded in.
     */
    /**
     * v1.6.3-beta (Denny video): baris kesorot jangan di
     * tengah -- naik ke sekitar sepertiga layar. Akar lama:
     * focal 38% dari tinggi VIEWPORT; saat kontrol hilang
     * viewport memanjang (v1.6.2) sehingga baris aktif turun
     * ke ~tengah layar. Sekarang focal dihitung dari tinggi
     * LAYAR (content): teks baris aktif mendarat di 33%
     * layar, sama persis saat kontrol kelihatan maupun
     * hilang, jadi tidak lompat saat auto-hide.
     * Atas viewport = inset + padding panel 16 + header 52.
     */
    private float lyricFocalPx() {
        int contentH = content != null ? content.getHeight() : 0;
        if (contentH <= 0) {
            contentH = getResources().getDisplayMetrics().heightPixels;
        }
        float focal = contentH * 0.33f - insetTop - dp(68);
        int vh = lyricsScroll != null ? lyricsScroll.getHeight() : 0;
        float max = vh > 0 ? vh * 0.52f : focal;
        return Math.max(dp(64), Math.min(focal, Math.max(dp(64), max)));
    }

    private void snapLyricsToActive() {
        if (lyricsScroll == null || lineViews.isEmpty()) return;
        lyricsScroll.post(() -> {
            if (panelMode != MODE_LYRICS || lineViews.isEmpty()) return;
            int pos = lyricClockPos();
            int idx = scrollFocusIndexAt(pos); // v1.6.4 tahan baris belum habis
            View el = idx >= 0 && idx < lineViews.size()
                    ? lineViews.get(idx) : lineViews.get(0);
            // Interlude tanpa sustained: snap ke titik-titik,
            // bukan baris terakhir (sapuan7 B10).
            boolean sustained = false;
            if (lyrics != null && lyrics.hasLines()) {
                for (LyricsEngine.Line l : lyrics.lines) {
                    if (pos >= l.startMs
                            && pos < Math.min(l.effectiveEndMs(),
                                    l.startMs + 20000)) {
                        sustained = true;
                        break;
                    }
                }
            }
            if (!sustained) {
                for (InterludeDotsView d : dotsViews) {
                    if (pos >= d.gapStartMs
                            && pos < d.gapEndMs - 350) {
                        el = d;
                        break;
                    }
                    if (pos >= d.gapEndMs - 350
                            && pos < d.gapEndMs
                            && d.lineIndex >= 0
                            && d.lineIndex < lineViews.size()) {
                        // 350ms terakhir gap fokus sudah ke
                        // bait berikut, bukan balik ke bait
                        // sebelumnya lalu berbalik arah.
                        el = lineViews.get(d.lineIndex);
                        break;
                    }
                }
            }
            int target = Math.max(0, Math.round(el.getTop()
                    + (el instanceof LyricLineView ? dp(14) : 0)
                    - lyricFocalPx()));
            lyricsScroll.scrollTo(0, target);
            lyricScrollPos = target;
            lyricFocusKey = Integer.MIN_VALUE;
            lyricScrollAnimActive = false;
            lyricFocusTop = -1;
            applyLyricWindowInstant(idx);
        });
    }

    /**
     * v1.6.0 (Denny): hanya 5 baris kelihatan (aktif +-2),
     * hanya baris aktif yang disorot. Terapkan seketika saat
     * panel dibuka/dirender supaya tidak ada kilatan banyak
     * baris / sorotan lama sebelum frame pertama jalan.
     */
    private void applyLyricWindowInstant(int idx) {
        // v1.6.1 (Denny): mekanisme sama persis ruangan Musik
        // -- semua baris kelihatan dan bergeser berbarengan,
        // tidak ada jendela 5 baris yang fade in/out (itu yang
        // terasa dobel + lompat saat kontrol hilang/muncul).
        int pos = lyricClockPos();
        for (int i = 0; i < lineViews.size(); i++) {
            LyricLineView v = lineViews.get(i);
            v.windowF = 1f;
            v.setAlpha(1f);
            // Romanisasi/backing baris yang span-nya sedang
            // jalan langsung tampil, tidak kedip (B10).
            boolean inSpan = lyrics != null && lyrics.hasLines()
                    && i < lyrics.lines.size()
                    && pos >= lyrics.lines.get(i).startMs - 120
                    && pos < Math.min(
                            lyrics.lines.get(i).effectiveEndMs() + 200,
                            lyrics.lines.get(i).startMs + 20000);
            v.setRomInstant(i == idx || inSpan ? 1f : 0f);
            if (i != idx && !inSpan) v.clearHighlight();
        }
        for (InterludeDotsView d : dotsViews) {
            d.setAlpha(1f);
            boolean inGap = pos >= d.gapStartMs
                    && pos < d.gapEndMs - 350;
            d.showF = inGap ? 1f : 0f;
            d.lastLayoutF = d.showF;
            d.requestLayout();
            d.progress = d.gapEndMs > d.gapStartMs
                    ? Math.max(0f, Math.min(1f,
                            (pos - d.gapStartMs) / (float)
                                    (d.gapEndMs - d.gapStartMs)))
                    : 1f;
            d.invalidate();
        }
    }

    // ---- font lirik (Pengaturan -> Font lirik) -----------------------------
    //
    // Pref "lyric_font" di prefs pengaturan yang sama
    // (SettingsActivity.PREFS), isinya nama font tampilan
    // ("Plus Jakarta Sans" default, "Poppins", "Inter",
    // "Montserrat", "Nunito", "Quicksand", "Oswald", "Lora",
    // "Playfair Display", "Caveat", "Pacifico",
    // "JetBrains Mono"). HANYA halaman lirik yang memakai
    // font ini (baris lirik + romanisasi + backing vocal di
    // LyricLineView, teks lirik polos); preview lirik di
    // pemutar (PreviewLyricView) TIDAK berubah.
    //
    // File font dimuat cara yang sama seperti Plus Jakarta
    // Sans proyek (Ui.font): Typeface.createFromAsset dari
    // assets/fonts/ dengan pola nama
    // "<NamaTanpaSpasi>-<Berat>.ttf" (Regular/Bold/
    // ExtraBold), mis. fonts/Poppins-ExtraBold.ttf.
    // Berat yang dipakai halaman lirik: baris utama 800,
    // backing 700, romanisasi/backing-romanisasi 400.
    // Font yang tidak punya berat tertentu (mis. Pacifico
    // hanya Regular, Caveat/Lora tanpa ExtraBold) cukup
    // menyediakan file yang ada: pemuat mencoba berat
    // diminta -> Bold -> Regular -> Plus Jakarta Sans
    // (Ui.font), jadi tidak pernah gagal/kosong.
    private static final Map<String, Typeface> LYRIC_FONT_CACHE =
            new LinkedHashMap<>();

    private String lyricFontName() {
        try {
            String name = getSharedPreferences(SettingsActivity.PREFS,
                    MODE_PRIVATE).getString("lyric_font",
                    "Plus Jakarta Sans");
            if (name == null || name.trim().isEmpty()) {
                return "Plus Jakarta Sans";
            }
            return name.trim();
        } catch (Throwable t) {
            return "Plus Jakarta Sans";
        }
    }

    /** Typeface font lirik terpilih untuk berat 400/700/800. */
    private Typeface lyricTypeface(int weight) {
        String name = lyricFontName();
        String base = name.replaceAll("[^A-Za-z0-9]", "");
        if (base.isEmpty()
                || base.equalsIgnoreCase("PlusJakartaSans")
                || base.equalsIgnoreCase("PlusJakartaSansDefault")
                || base.equalsIgnoreCase("Default")) {
            return Ui.font(this, weight);
        }
        String key = base.toLowerCase(java.util.Locale.ROOT)
                + "|" + weight;
        synchronized (LYRIC_FONT_CACHE) {
            Typeface hit = LYRIC_FONT_CACHE.get(key);
            if (hit != null) return hit;
        }
        String[] tries = weight >= 800
                ? new String[]{"ExtraBold", "Bold", "Regular"}
                : weight >= 600
                ? new String[]{"Bold", "ExtraBold", "Regular"}
                : new String[]{"Regular", "Bold", "ExtraBold"};
        Typeface out = null;
        for (String w : tries) {
            try {
                out = Typeface.createFromAsset(getAssets(),
                        "fonts/" + base + "-" + w + ".ttf");
                if (out != null) break;
            } catch (Throwable ignored) {
                out = null;
            }
        }
        if (out == null) out = Ui.font(this, weight);
        synchronized (LYRIC_FONT_CACHE) {
            LYRIC_FONT_CACHE.put(key, out);
        }
        return out;
    }

    /** Terapkan font lirik terpilih ke baris yang sudah ada
     *  (sekembalinya dari Pengaturan); preview tidak disentuh. */
    private void applyLyricFontIfChanged() {
        String name = lyricFontName();
        if (name.equals(appliedLyricFont)) return;
        appliedLyricFont = name;
        for (LyricLineView v : lineViews) v.applyLyricFont();
        // Lirik polos (tanpa baris timed) tidak punya
        // LyricLineView: render ulang supaya fontnya ikut.
        if (lineViews.isEmpty() && lyrics != null
                && !lyrics.hasLines() && lyrics.plain != null
                && lyricsBox != null) {
            renderLyrics();
        }
    }

    private String lyricSizePref() {
        try {
            String v = getSharedPreferences(SettingsActivity.PREFS,
                    MODE_PRIVATE).getString("lyricSize", "medium");
            return "small".equals(v) || "large".equals(v)
                    ? v : "medium";
        } catch (Throwable t) {
            return "medium";
        }
    }

    private float lyricSizeScale() {
        String v = lyricSizePref();
        return "small".equals(v) ? 0.85f
                : "large".equals(v) ? 1.15f : 1f;
    }

    /**
     * Audit v1.20-22: romanisasi/ukuran lirik diubah di
     * Pengaturan harus langsung berlaku untuk lagu yang
     * sedang terbuka. Dulu keduanya hanya dibaca saat
     * LyricLineView dibuat, jadi lagu terbuka tidak
     * berubah sampai ganti lagu/buka ulang.
     */
    private void applyLyricPrefsIfChanged(String romMode) {
        String size = lyricSizePref();
        if (size.equals(appliedLyricSize)
                && romMode != null
                && romMode.equals(appliedRomanisation)) {
            return;
        }
        boolean first = appliedLyricSize == null
                && appliedRomanisation == null;
        appliedLyricSize = size;
        appliedRomanisation = romMode;
        if (first) return; // render awal sudah memakai pref ini
        for (LyricLineView v : lineViews) v.applyLyricPrefs();
        if (lineViews.isEmpty() && lyrics != null
                && !lyrics.hasLines() && lyrics.plain != null
                && lyricsBox != null) {
            renderLyrics(); // lirik polos ikut ukuran baru
        }
        // Preview: paksa setLine ulang supaya romanisasi
        // preview dibangun dengan mode baru.
        previewIdx = -2;
        if (preview != null) updatePreview(lyricClockPos());
        if (panelMode == MODE_LYRICS) {
            lyricFocusKey = Integer.MIN_VALUE;
            snapLyricsToActive();
        }
    }

    /** Lirik polos + romanisasi per baris bila diminta. */
    private String plainWithRom(String plain) {
        String mode = SettingsActivity.romanisationMode(this);
        if ("hide".equals(mode) || plain == null) return plain;
        StringBuilder b = new StringBuilder();
        for (String l : plain.split("\n", -1)) {
            if (b.length() > 0) b.append("\n");
            b.append(l);
            String rom = Romanizer.romanize(l.trim());
            if (!rom.isEmpty() && !rom.equalsIgnoreCase(l.trim())
                    && ("always".equals(mode)
                            || Romanizer.needsRomanization(l))) {
                b.append("\n").append(rom);
            }
        }
        return b.toString();
    }

    private void renderLyrics() {
        appliedLyricFont = lyricFontName();
        appliedLyricSize = lyricSizePref();
        appliedRomanisation =
                SettingsActivity.romanisationMode(this);
        lyricsBox.removeAllViews();
        lineViews.clear();
        dotsViews.clear();
        if (lyricsLoading) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER);
            row.setPadding(0, dp(28), 0, dp(28));
            SpinnerView sp = new SpinnerView(this);
            row.addView(sp, new LinearLayout.LayoutParams(dp(22), dp(22)));
            TextView t = text("Memuat lirik…", 15, false, argb(0.85f));
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tLp.leftMargin = dp(12);
            row.addView(t, tLp);
            lyricsBox.addView(row);
            return;
        }
        if (lyrics == null) {
            TextView t = text(lyricsOffline
                            ? "Mode offline: lirik belum tersimpan."
                            : "Lirik untuk lagu ini tidak ditemukan.",
                    15, false, argb(0.85f));
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(16), dp(28), dp(16), dp(28));
            lyricsBox.addView(t);
            return;
        }
        if (lyrics.hasLines()) {
            // Spacer atas setinggi titik fokus (cermin spacer
            // bawah): tanpa ini bait pertama/kedua tidak bisa
            // mencapai focal (target terpotong 0, blok diam)
            // lalu bait ketiga melompat jauh sekaligus --
            // itulah patah-patah interlude->bait1->bait2,
            // sedangkan bait lanjut jaraknya teratur mulus.
            View topSpacer = new View(this);
            int topSpacerH = Math.max(dp(14),
                    Math.round(lyricFocalPx()) - dp(20));
            lyricsBox.addView(topSpacer, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, topSpacerH));
            List<LyricsEngine.Line> lines = lyrics.lines;
            for (int i = 0; i < lines.size(); i++) {
                LyricsEngine.Line line = lines.get(i);
                // v1.2.9: three-dot interlude INLINE between the
                // lines (Music space), for the intro and for any
                // instrumental gap of at least 3s. It folds open
                // in place while the gap plays, dots lighting in
                // turn, then folds away as the next line starts.
                int gapStart = i == 0 ? 0
                        : lines.get(i - 1).effectiveEndMs();
                if (line.startMs - gapStart >= 3000) {
                    InterludeDotsView dots =
                            new InterludeDotsView(gapStart, line.startMs);
                    dots.lineIndex = i;
                    dotsViews.add(dots);
                    lyricsBox.addView(dots, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                LyricLineView tv = new LyricLineView(line);
                lineViews.add(tv);
                // Bleed: view extends dp(8) past the text on
                // both sides (text inset inside the view), so
                // shadow-blur/scale overflow is drawn, not
                // clipped at the text edge. Text x unchanged.
                LinearLayout.LayoutParams tvLp =
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                tvLp.leftMargin = -dp(14); // v1.6.3-beta bleed 14dp
                tvLp.rightMargin = -dp(14);
                lyricsBox.addView(tv, tvLp);
            }
            // Bottom spacer so the last lines can rise to the
            // focal point. Fixed estimate (no delayed resize:
            // that made the lyrics jump after panel open).
            View bottomSpacer = new View(this);
            int vh = lyricsScroll.getHeight() > 0
                    ? lyricsScroll.getHeight()
                    : getResources().getDisplayMetrics().heightPixels / 2;
            // Spacer dari viewport terbesar (kontrol hilang)
            // supaya baris terakhir mencapai titik fokus.
            int fullVh = Math.max(vh, panelHeightHidden());
            lyricsBox.addView(bottomSpacer, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Math.round(fullVh * 0.80f))); // v1.6.3-beta focal 1/3 layar
        } else if (lyrics.plain != null) {
            TextView tv = new TextView(this);
            tv.setText(plainWithRom(lyrics.plain));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP,
                    19 * lyricSizeScale());
            tv.setTypeface(lyricTypeface(700));
            tv.setTextColor(argb(0.95f));
            tv.setLineSpacing(0, 1.6f);
            tv.setPadding(0, dp(10), 0, dp(18));
            lyricsBox.addView(tv);
        }
        // Source credit.
        String credit = "Sumber: " + lyrics.source
                + (lyrics.footer != null && !lyrics.footer.isEmpty()
                    ? " • " + lyrics.footer : "");
        TextView creditView = text(credit, 13, false, argb(0.80f));
        creditView.setMinimumHeight(dp(48));
        creditView.setGravity(Gravity.CENTER);
        creditView.setPadding(0, dp(18), 0, dp(6));
        if (lyrics.sourceUrl != null && !lyrics.sourceUrl.isEmpty()) {
            final String url = lyrics.sourceUrl;
            creditView.setContentDescription(
                    credit + ". Ketuk untuk membuka sumber lirik");
            creditView.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception ignored) {}
            });
        }
        lyricsBox.addView(creditView);
        activeLine = -1;
        previewIdx = -2;
        lyricScrollPos = -1f;
        lyricFocusKey = Integer.MIN_VALUE;
        lyricScrollAnimActive = false;
        lyricFocusTop = -1;
        updateLyricsProgress(PlayerService.positionMs(), true);
        applyLyricWindowInstant(activeLine);
    }

    /**
     * v1.2.9: the live lyric line under the title on the player
     * page follows the active line exactly like the lyrics page
     * (next line during an interlude, first line before it
     * starts), crossfading/sliding when it changes.
     */
    private void updatePreview(int posMs) {
        String next;
        int idx;
        int upperIdx = -1;
        LyricsEngine.Line previewLine = null;
        LyricsEngine.Line upperLine = null;
        // v1.27.3 (Denny): mode preview diinisialisasi SEBELUM
        // return interlude. Dulu blok ini di bawah, jadi selama
        // intro titik previewIdx=-3, lalu frame bait pertama
        // inisialisasi menimpanya jadi -2 (first) dan transisi
        // lembut v1.27 tidak pernah jalan di buka pemutar baru:
        // titik langsung pop jadi teks alpha penuh = patah.
        // Mode dikunci per lagu/sumber: ada timing kata asli =
        // kata perkata sepanjang lagu; tanpa = bait per bait.
        if (lyrics != previewModeFor) {
            previewModeFor = lyrics;
            int withWords = 0, total = 0;
            if (lyrics != null && lyrics.hasLines()) {
                for (LyricsEngine.Line l : lyrics.lines) {
                    if (l.text == null || l.text.trim().isEmpty())
                        continue;
                    total++;
                    if ((l.words != null && l.words.size() > 1)
                            || (l.backingWords != null
                                    && l.backingWords.size() > 1))
                        withWords++;
                }
            }
            previewWordMode = total > 0 && withWords > 0;
            preview.setWordMode(previewWordMode);
            previewIdx = -2;
            previewUpperIdx = -1;
        }
        if (lyrics != null && lyrics.hasLines()) {
            List<LyricsEngine.Line> lines = lyrics.lines;
            idx = activeIndexAt(posMs);
            // v1.27.3: intro >=3dtk titiknya dipertahankan
            // sampai bait pertama benar-benar mulai; dulu
            // 3dtk terakhir bait sudah tampil padahal
            // interlude belum selesai.
            if (idx < 0 && !lines.isEmpty()
                    && lines.get(0).startMs >= 3000
                    && posMs < lines.get(0).startMs) {
                preview.preloadLine(lines.get(0));
                preview.setInterlude(true); // v1.8.0 intro dots
                preview.setPos(posMs);
                previewIdx = -3;
                previewUpperIdx = -1;
                return;
            }
            if (idx < 0) {
                idx = 0;
            } else if (posMs >= lines.get(idx).effectiveEndMs()
                    && idx + 1 < lines.size()
                    && lines.get(idx + 1).startMs
                            - lines.get(idx).effectiveEndMs() >= 3000
                    && !anyLineActiveAt(posMs)) {
                // v1.7.8 interlude: tiga titik besar berdenyut
                // di tengah preview, bukan baris berikutnya.
                // Bait sustained yang masih aktif menahan
                // titik ini (anyLineActiveAt), preview tetap
                // menampilkan bait itu.
                preview.preloadLine(lines.get(idx + 1));
                preview.setInterlude(true);
                preview.setPos(posMs);
                previewIdx = -3;
                previewUpperIdx = -1;
                return;
            }
            idx = Math.min(idx, lines.size() - 1);
            // v1.27.10 (Denny): preview bergulir; bait atas
            // yang utama/backing-nya belum habis tetap
            // tampil, tidak dilompati bait terbaru.
            upperIdx = previewUpperIndexAt(posMs, idx);
            if (upperIdx >= 0
                    && !previewBackingActiveAt(
                            lines.get(upperIdx), posMs)
                    && posMs >= lines.get(idx).effectiveEndMs()
                    && idx + 1 < lines.size()
                    && lines.get(idx + 1).startMs
                            - lines.get(idx).effectiveEndMs()
                                    >= 3000) {
                // Bait bawah sudah habis dan bait berikutnya
                // masih >=3dtk lagi: jangan tampilkan bait
                // basi di bawah bait sustained; sustained
                // sendirian di tengah sampai bait berikut
                // benar-benar mulai.
                idx = upperIdx;
                upperIdx = -1;
            }
            previewLine = lines.get(idx);
            next = previewLine.text;
            upperLine = upperIdx >= 0
                    ? lines.get(upperIdx) : null;
        } else if (lyrics != null && lyrics.plain != null
                && !lyrics.plain.trim().isEmpty()) {
            idx = -1;
            next = "";
            for (String l : lyrics.plain.split("\n")) {
                if (!l.trim().isEmpty()) { next = l.trim(); break; }
            }
            String rom = Romanizer.romanize(next);
            String mode = SettingsActivity.romanisationMode(this);
            if (!"hide".equals(mode) && !rom.isEmpty()
                    && !rom.equalsIgnoreCase(next)
                    && ("always".equals(mode)
                            || Romanizer.needsRomanization(next))) {
                next = next + "\n" + rom;
            }
        } else {
            idx = -1;
            // Audit v1.20-23: "Menelusuri buku lagu" hanya
            // selagi benar-benar memuat; selesai tanpa
            // lirik harus jujur, bukan loading selamanya.
            next = lyricsLoading
                    ? "Menelusuri buku lagu"
                    : Lang.t(this,
                            "Lirik untuk lagu ini tidak ditemukan.");
        }
        preview.setInterlude(false);
        if (idx == previewIdx && upperIdx == previewUpperIdx
                && next.equals(preview.text())) {
            // Pasangan bait sama, sweep kata tetap jalan
            // live di kedua bait.
            preview.setPos(posMs);
            return;
        }
        boolean first = previewIdx == -2;
        boolean fromInterlude = previewIdx == -3;
        // Animasi hanya untuk perpindahan yang berhubungan:
        // bait yang sama bertahan (satu->dua, dua->satu,
        // sustained + bait bawah berganti, mundur satu
        // bait) atau maju tepat satu bait. Seek jauh /
        // ganti lagu / sumber / panel / morph = snap,
        // tidak ada crossfade dari bait yang tidak terkait.
        boolean shared = idx == previewIdx
                || idx == previewUpperIdx
                || (upperIdx >= 0
                        && (upperIdx == previewIdx
                                || upperIdx == previewUpperIdx));
        boolean animate = !first && panelMode == MODE_NONE
                && !panelAnimating && !sheetMorphing
                && (fromInterlude || shared
                        || idx == previewIdx + 1);
        previewIdx = idx;
        previewUpperIdx = upperIdx;
        preview.animate().cancel();
        preview.setAlpha(1f);
        preview.setTranslationY(0f);
        preview.setScaleX(1f);
        preview.setScaleY(1f);
        preview.setPreviewLines(upperLine, previewLine, next,
                posMs, animate, fromInterlude, first);
        preview.setPos(posMs);
    }

    private static int backingEndEff(LyricsEngine.Line line) {
        int end = line.backingEndMs;
        if (line.backingWords != null) {
            for (LyricsEngine.Word w : line.backingWords) {
                end = Math.max(end, w.endMs);
            }
        }
        return end;
    }

    private boolean anyLineActiveAt(int posMs) {
        if (lyrics == null || !lyrics.hasLines()) return false;
        for (LyricsEngine.Line l : lyrics.lines) {
            if (posMs >= l.startMs
                    && posMs < Math.min(l.effectiveEndMs(),
                            l.startMs + 20000)) return true;
        }
        return false;
    }

    private int activeIndexAt(int posMs) {
        if (lyrics == null || !lyrics.hasLines()) return -1;
        List<LyricsEngine.Line> lines = lyrics.lines;
        int idx = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (posMs >= lines.get(i).startMs) idx = i;
            else break;
        }
        // v1.6.2 (Denny): baris panjang/backing yang belum
        // habis berjalan BERBARENGAN dengan baris di bawahnya
        // (Prince Aaa- 2:37-2:48 tumpang tindih 4 baris).
        // Indeks ini untuk preview = baris terbaru yang sudah
        // mulai; sorotan tiap baris ditentukan span-nya
        // sendiri di lyricFrame, jadi baris lama yang masih
        // berjalan tetap menyala bersama baris baru.
        return idx;
    }

    /**
     * v1.6.4 (Denny video): kalau Prince Aaa- belum habis,
     * yang disorot jangan otomatis naik dulu -- tunggu habis
     * baru naik. Akar lama: fokus scroll = baris TERBARU
     * (activeIndexAt), jadi blok lirik bergeser naik mengikuti
     * baris-baris bawah dan Prince Aaa- terdorong naik/hilang
     * dari atas padahal masih dinyanyikan. Sekarang fokus
     * scroll = baris aktif PALING AWAL yang span-nya belum
     * habis (termasuk backing vocal): blok diam di baris itu,
     * baris-baris bawah tetap menyala berbarengan di bawahnya,
     * dan setelah baris panjang itu habis fokus baru naik
     * (meredam mulus) ke baris yang sedang berjalan.
     * Pengaman: kalau baris yang ditahan tertinggal >6 baris
     * dari baris terbaru (data end sangat panjang), lepas
     * tahanannya supaya baris berjalan tidak hilang di bawah
     * layar. Cap span 20 dtk sama seperti sorotan.
     */
    /** Bait utama masih benar-benar dinyanyikan di posMs:
     *  span utama (backing tidak dihitung), cap 20dtk sama
     *  seperti sorotan halaman lirik supaya end rusak yang
     *  sangat panjang tidak menahan preview selamanya. */
    private boolean previewMainActiveAt(LyricsEngine.Line line,
                                        int posMs) {
        int end = line.mainEndMs();
        if (end <= line.startMs) return false;
        end = Math.min(end, line.startMs + 20000);
        return posMs >= line.startMs && posMs < end;
    }

    /** Backing vocal bait ini masih dinyanyikan di posMs
     *  (cap 20dtk dari mulai backing, sama pengaman span
     *  utama, supaya data end rusak tidak menahan preview). */
    private boolean previewBackingActiveAt(
            LyricsEngine.Line line, int posMs) {
        if (line == null || !line.hasBacking()) return false;
        int start = line.backingStartMs > 0
                ? line.backingStartMs : line.startMs;
        int end = Math.min(backingEndEff(line) + 200,
                start + 20000);
        return posMs >= start - 250 && posMs < end;
    }

    /**
     * v1.27.10 (Denny): preview bergulir seperti halaman
     * lirik, menggantikan aturan v1.27.6 yang melompat ke
     * bait terbaru bila ada backing vocal -- aturan itu
     * ternyata memotong backing vocal bait pertama sebelum
     * habis. Sekarang bait atas adalah bait aktif paling
     * awal, baik bait utamanya maupun backing vocal-nya
     * yang belum habis, jadi tidak ada yang terpotong:
     * tanpa backing vocal dua bait tampil berdua; dengan
     * backing vocal bait berjalan di tengah, backing bait
     * sebelumnya tetap di atas sampai habis, backing bait
     * berjalan di bawahnya. Sustained panjang (Prince
     * Aaa-) tetap di atas, bait bawah berganti satu-satu.
     * Maksimal dua bait, umum tanpa kasus judul lagu.
     */
    private int previewUpperIndexAt(int posMs, int latest) {
        if (latest <= 0) return -1;
        List<LyricsEngine.Line> lines = lyrics.lines;
        if (lines.get(latest).text == null
                || lines.get(latest).text.trim().isEmpty())
            return -1;
        for (int i = 0; i < latest; i++) {
            LyricsEngine.Line line = lines.get(i);
            if (line.text == null
                    || line.text.trim().isEmpty()) continue;
            if (previewMainActiveAt(line, posMs)
                    || previewBackingActiveAt(line, posMs))
                return i;
        }
        return -1;
    }

    private int scrollFocusIndexAt(int posMs) {
        int idx = activeIndexAt(posMs);
        if (idx < 0) return idx;
        List<LyricsEngine.Line> lines = lyrics.lines;
        int focus = idx;
        for (int i = 0; i <= idx; i++) {
            LyricsEngine.Line line = lines.get(i);
            // v1.8.2 (Denny video fokus balik ke Red Velvet
            // di 0:43): backing/end panjang saja tidak lagi
            // menahan fokus belasan detik. Tahan dari akhir
            // baris utama (Prince Aaa- tetap), backing hanya
            // bila selesai <=4dtk sesudahnya (aturan backing
            // habis dulu tetap untuk backing dekat).
            int spanEnd = line.mainEndMs();
            int bEnd = backingEndEff(line);
            if (bEnd > spanEnd && bEnd <= spanEnd + 4000) {
                spanEnd = bEnd;
            }
            if (spanEnd <= line.startMs) spanEnd = line.startMs + 4000;
            spanEnd = Math.min(spanEnd, line.startMs + 20000);
            if (posMs >= line.startMs && posMs < spanEnd) {
                focus = i;
                break;
            }
        }
        if (idx - focus > 6) return idx;
        return focus;
    }

    private void updateLyricsProgress(int posMs, boolean force) {
        lyricClockBasePos = posMs;
        lyricClockBaseAt = SystemClock.elapsedRealtime();
        long nowC = SystemClock.elapsedRealtime();
        // v1.8.0: posisi 0 saat re-prepare/buffering tengah
        // lagu bukan seek ke awal -- abaikan, jangan reset.
        if (posMs == 0 && clockPos > 3000
                && PlayerService.buffering && !force) return;
        // Ambang snap 600ms: seek kecil dulu dikejar slew
        // 1,15 = tertinggal belasan detik. Pause: snap persis.
        if (clockPos < 0 || force
                || Math.abs(posMs - clockPos) > 600
                || !PlayerService.playing) {
            clockPos = posMs; // seek/skip/ganti lagu: lompat
        }
        clockTargetPos = posMs;
        clockTargetAt = nowC;
        if (clockAt == 0) clockAt = nowC;
        int clocked = lyricClockPos();
        if (lyrics == null || !lyrics.hasLines()) {
            updatePreview(clocked);
            return;
        }
        int idx = activeIndexAt(clocked);
        if (idx != activeLine || force) {
            activeLine = idx;
            if (force) lyricScrollPos = -1f; // snap once, then damp
        }
        updatePreview(clocked);
    }

    // ---- smooth per-frame lyrics (Music space system) ----

    private void startLyricFrames() {
        if (lyricFrameRunning) return;
        lyricFrameRunning = true;
        final int gen = ++lyricFrameGen;
        Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
            @Override public void doFrame(long frameTimeNanos) {
                // Generasi: pause/resume cepat tidak melipat
                // loop frame (mega PA#4).
                if (!lyricFrameRunning || finishing
                        || gen != lyricFrameGen) return;
                // Jeda di mode cover: tidak perlu 60fps.
                if (!PlayerService.playing
                        && panelMode != MODE_LYRICS) {
                    handler.postDelayed(() -> {
                        if (lyricFrameRunning && !finishing
                                && gen == lyricFrameGen) {
                            Choreographer.getInstance()
                                    .postFrameCallback(this);
                        }
                    }, 250);
                    return;
                }
                try { lyricFrame(frameTimeNanos / 1000000L); } catch (Throwable ignored) {}
                Choreographer.getInstance().postFrameCallback(this);
            }
        });
    }

    /** v1.7.8 LyricClock: maju sendiri, koreksi slew
     *  maks +25%/-50%, tidak mundur tanpa seek. + offset. */
    private int lyricClockPos() {
        long now = SystemClock.elapsedRealtime();
        if (clockPos < 0) {
            clockPos = PlayerService.positionMs();
            clockTargetPos = (int) clockPos;
            clockTargetAt = now; clockAt = now;
        }
        long dt = Math.max(0, Math.min(1000, now - clockAt));
        clockAt = now;
        // v1.7.9: v1.7.8 jam tetap maju saat buffering dan
        // boleh lari 750ms di depan posisi asli -- kata
        // menyala sebelum dinyanyikan (sinkron rusak).
        // Sekarang: buffering = jam diam, ekstrapolasi poll
        // maks 300ms, jam tidak pernah >120ms di depan
        // target, slew lebih lembut supaya kecepatan kata
        // tidak berdenyut.
        if (PlayerService.playing && !PlayerService.buffering
                && dt > 0) {
            // Tempo AudioFx: jam lirik ikut faktor tempo,
            // sinkron tidak rusak di tempo != 100%.
            double tempo = AudioFx.currentSpeed(this);
            double target = clockTargetPos
                    + Math.min(300, now - clockTargetAt) * tempo;
            double err = target - clockPos;
            // Deadband 40ms: jitter poll tidak membuat
            // kecepatan kata berdenyut. Err besar (seek
            // kecil) dikejar lebih cepat, tidak tertinggal.
            double rate = Math.abs(err) < 40 ? 1.0
                    : Math.abs(err) > 300
                            ? Math.max(0.5, Math.min(2.0,
                                    1.0 + err / 600.0))
                            : Math.max(0.7, Math.min(1.15,
                                    1.0 + err / 1200.0));
            double before = clockPos;
            clockPos += dt * rate * tempo;
            // Cap depan tidak boleh MEMUNDURKAN jam.
            if (clockPos > target + 120)
                clockPos = Math.max(before, target + 120);
        }
        return (int) Math.round(clockPos) + lyricOffsetMs;
    }

    private void lyricFrame(long frameNowMs) {
        if (lyrics == null || !lyrics.hasLines()) return;
        // v1.3.1: no per-line ease/invalidate (shadow-blur text)
        // while the panel morph runs; it resumes on land.
        int pos = lyricClockPos();
        // v1.6.0: easing berbasis waktu, bukan jumlah frame.
        // Di HP Denny frame bisa jauh di bawah 60fps saat
        // merekam layar; faktor per-frame lama membuat sorotan
        // baris lama membeku terang berdetik-detik (banyak
        // baris tersorot bersamaan) dan scroll mengejar
        // terlambat lalu terasa lompat.
        // Waktu vsync frame, bukan waktu callback dieksekusi:
        // jitter callback tidak lagi jadi langkah scroll
        // tidak rata (bait awal patah, bait lanjut mulus).
        long nowMs = frameNowMs > 0 ? frameNowMs
                : SystemClock.elapsedRealtime();
        long dtMs = lastLyricFrameAt == 0 ? 16
                : Math.max(1, Math.min(100, nowMs - lastLyricFrameAt));
        lastLyricFrameAt = nowMs;
        float easeF = 1f - (float) Math.exp(-dtMs / 90.0);
        float backingEaseF = 1f - (float) Math.exp(-dtMs / 140.0);
        float windowEaseF = 1f - (float) Math.exp(-dtMs / 160.0);
        if (sheetMorphing) return;
        if (panelAnimating) return; // v1.7.7 preview redraw per frame = patah
        int idx = activeIndexAt(pos);
        if (idx != activeLine) {
            activeLine = idx;
        }
        // Preview tersembunyi di mode lirik: memperbaruinya
        // tiap frame hanya membakar headroom frame awal.
        if (panelMode != MODE_LYRICS) updatePreview(pos);
        if (lineViews.isEmpty()) return;
        List<LyricsEngine.Line> lines = lyrics.lines;
        // In an interlude gap no line is active: previous line
        // settles back, dots take the focus (Music space).
        InterludeDotsView activeDots = null;
        InterludeDotsView upcomingDots = null;
        for (InterludeDotsView d : dotsViews) {
            boolean inGap = pos >= d.gapStartMs
                    && pos < d.gapEndMs - 350;
            float prog = d.gapEndMs > d.gapStartMs
                    ? (pos - d.gapStartMs)
                            / (float) (d.gapEndMs - d.gapStartMs)
                    : 1f;
            d.ease(inGap ? 1f : 0f,
                    Math.max(0f, Math.min(1f, prog)), backingEaseF);
            float dotsTarget = 1f; // v1.6.1 ruangan Musik: selalu kelihatan
            if (Math.abs(dotsTarget - d.getAlpha()) > 0.004f) {
                d.setAlpha(d.getAlpha()
                        + (dotsTarget - d.getAlpha()) * windowEaseF);
            }
            if (inGap) activeDots = d;
            if (pos >= d.gapEndMs - 350 && pos < d.gapEndMs) {
                upcomingDots = d;
            }
        }
        String romMode = SettingsActivity.romanisationMode(this);
        for (int i = 0; i < lineViews.size() && i < lines.size(); i++) {
            LyricsEngine.Line line = lines.get(i);
            // v1.6.2 (Denny): sorotan per span sendiri, boleh
            // BERSAMAAN. Baris panjang/backing yang belum
            // habis (Prince Aaa- sampai 2:48) tetap menyala
            // + sweep-nya jalan terus berbarengan dengan
            // baris-baris di bawahnya yang bergantian aktif;
            // yang sudah lewat end-nya mati, yang belum mulai
            // tidak disorot. Cap 20 dtk: data end rusak tidak
            // menyalakan baris selamanya.
            int spanEnd = line.effectiveEndMs();
            if (spanEnd <= line.startMs) spanEnd = line.startMs + 4000;
            spanEnd = Math.min(spanEnd, line.startMs + 20000);
            // Titik interlude tidak membunuh sustained/backing
            // yang masih berjalan (sapuan7 B1).
            boolean active = pos >= line.startMs && pos < spanEnd;
            boolean past = pos >= spanEnd;
            float backingTarget = line.hasBacking()
                    && pos >= line.backingStartMs - 250
                    && pos <= backingEndEff(line) + 200 ? 1f : 0f;
            // v1.6.5 (Denny): romanisasi seperti interlude &
            // backing vocal -- keluar kalau diperlukan saja,
            // yaitu saat barisnya aktif (muncul 250ms sebelum
            // mulai supaya sweep kata pertama sudah terbaca,
            // melipat lagi setelah baris habis). Baris panjang
            // yang tumpang tindih tetap menampilkan
            // romanisasinya berbarengan selama span-nya jalan.
            int romEnd = Math.min(line.effectiveEndMs() + 200,
                    line.startMs + 20000);
            float romTarget = "always".equals(romMode) ? 1f
                    : pos >= line.startMs - 120
                            && pos < romEnd ? 1f : 0f;
            // v1.3.0: only the active line carries the white
            // sweep layer. Past lines used to keep it at 45%,
            // which made every line look equally bright
            // (Denny screenshot). Far lines are not invalidated
            // per frame (panel animation smoothness).
            // v1.6.0: jendela 5 baris (aktif +-2). Saat Denny
            // scroll manual semua baris ditampilkan lagi supaya
            // bisa membaca ke depan; setelah diam, jendela
            // 5 baris kembali dengan fade, bukan pop.
            float windowTarget = 1f; // v1.6.1 semua baris kelihatan (ruangan Musik)
            LyricLineView lv = lineViews.get(i);
            if (Math.abs(i - idx) <= 2 || active
                    || backingTarget > 0 || romTarget > 0
                    || lv.activeF > 0.004f
                    || lv.backingF > 0.004f
                    || lv.romF > 0.004f) {
                lineViews.get(i).ease(active ? 1f : 0f,
                        active ? 1f : 0f,
                        backingTarget, romTarget, pos, past,
                        easeF, backingEaseF,
                        windowTarget, windowEaseF);
            } else if (!active) {
                // Di luar jendela ease: sorotan lama wajib mati,
                // tidak boleh membeku terang; alpha jendela
                // langsung ke target (di luar layar, tidak
                // perlu fade ~100 baris per frame).
                LyricLineView far = lineViews.get(i);
                far.clearHighlight();
                if (far.windowF != windowTarget) {
                    far.windowF = windowTarget;
                    far.setAlpha(windowTarget);
                }
            }
        }
        // v1.6.5 (Denny): fokus ke sorotan LANGSUNG, jangan
        // naik-turun mencari. Akar lama: redaman eksponensial
        // (tau 220ms, ekor panjang) mengejar target yang terus
        // bergerak karena tinggi fold backing/romanisasi/
        // interlude di atas baris fokus berubah-ubah, dan
        // setelah scroll manual/seek ia merayap melewati
        // baris-baris lain seperti mencari. Sekarang:
        // 1) fokus berganti / kembali dari scroll manual /
        //    seek: SATU animasi langsung berdurasi tetap
        //    (ease-out, tanpa overshoot, maks 560ms sejauh apa
        //    pun) ke baris yang disorot;
        // 2) selama fokus sama, baris fokus dipaku di posisi
        //    layarnya: perubahan tinggi fold di atasnya
        //    dikompensasi seketika pada scroll, jadi baris
        //    yang disorot tidak naik-turun.
        if (panelMode == MODE_LYRICS && !panelAnimating) {
            // Eksplorasi TalkBack menahan auto-scroll sama
            // seperti scroll manual (sapuan4 L3).
            for (LyricLineView v : lineViews) {
                if (v.isAccessibilityFocused()) {
                    lyricsUserScrollAt =
                            System.currentTimeMillis();
                    break;
                }
            }
            if (System.currentTimeMillis() - lyricsUserScrollAt
                    <= 4000) {
                // Denny sedang scroll manual: ikuti posisinya,
                // reset kunci fokus supaya kembalinya nanti
                // langsung meluncur ke sorotan.
                lyricScrollPos = lyricsScroll.getScrollY();
                lyricFocusKey = Integer.MIN_VALUE;
                lyricScrollAnimActive = false;
                lyricFocusTop = -1;
            } else {
                int focusIdx = scrollFocusIndexAt(pos); // v1.6.4
                boolean sustained = anyLineActiveAt(pos);
                View el = activeDots != null && !sustained
                        ? activeDots
                        : upcomingDots != null && !sustained
                                && upcomingDots.lineIndex >= 0
                                && upcomingDots.lineIndex
                                        < lineViews.size()
                                ? lineViews.get(
                                        upcomingDots.lineIndex)
                        : focusIdx >= 0
                                && focusIdx < lineViews.size()
                                ? lineViews.get(focusIdx)
                                : lineViews.isEmpty() ? null
                                        : lineViews.get(0);
                if (el != null) {
                    int key = activeDots != null && !sustained
                            ? -1000 - activeDots.lineIndex
                            : upcomingDots != null && !sustained
                                    ? upcomingDots.lineIndex
                                    : focusIdx;
                    float target = Math.max(0, el.getTop()
                            + (el instanceof LyricLineView
                                    ? dp(14) : 0)
                            - lyricFocalPx());
                    if (lyricScrollPos < 0) {
                        lyricScrollPos =
                                lyricsScroll.getScrollY();
                    }
                    if (key != lyricFocusKey) {
                        lyricFocusKey = key;
                        lyricScrollAnimFrom = lyricScrollPos;
                        lyricScrollAnimTo = target;
                        lyricScrollAnimTop = el.getTop();
                        lyricScrollAnimStart = nowMs;
                        float dist = Math.abs(
                                target - lyricScrollPos);
                        lyricScrollAnimDur = (int) Math.max(300,
                                Math.min(560, 300 + dist * 0.45f));
                        lyricScrollAnimActive =
                                dist > 0.5f;
                        if (!lyricScrollAnimActive) {
                            lyricScrollPos = target;
                            lyricsScroll.scrollTo(0,
                                    Math.round(target));
                        }
                    }
                    if (lyricScrollAnimActive) {
                        // Target dibekukan saat animasi mulai;
                        // fold di atas fokus digeser persis
                        // sebesar delta top, perubahan tinggi
                        // panel/focal tidak lagi jadi lompatan
                        // kecepatan di tengah animasi.
                        if (lyricScrollAnimTop >= 0
                                && el.getTop()
                                        != lyricScrollAnimTop) {
                            float delta = el.getTop()
                                    - lyricScrollAnimTop;
                            lyricScrollAnimFrom += delta;
                            lyricScrollAnimTo += delta;
                            lyricScrollAnimTop = el.getTop();
                        }
                        float pr = Math.min(1f,
                                (nowMs - lyricScrollAnimStart)
                                        / (float) Math.max(1,
                                                lyricScrollAnimDur));
                        float eased = 1f - (1f - pr)
                                * (1f - pr) * (1f - pr);
                        lyricScrollPos = lyricScrollAnimFrom
                                + (lyricScrollAnimTo
                                        - lyricScrollAnimFrom)
                                        * eased;
                        lyricsScroll.scrollTo(0,
                                Math.round(lyricScrollPos));
                        if (pr >= 1f) {
                            lyricScrollAnimActive = false;
                        }
                    } else if (lyricFocusTop >= 0
                            && el.getTop() != lyricFocusTop) {
                        // Paku baris fokus: fold romanisasi/
                        // backing/interlude di atasnya mengubah
                        // top-nya; kompensasi persis sebesar
                        // itu supaya di layar ia tidak bergerak.
                        lyricScrollPos += el.getTop()
                                - lyricFocusTop;
                        if (lyricScrollPos < 0) {
                            lyricScrollPos = 0;
                        }
                        lyricsScroll.scrollTo(0,
                                Math.round(lyricScrollPos));
                    }
                    lyricFocusTop = el.getTop();
                    lyricFocusEl = el;
                }
            }
        } else if (panelMode != MODE_LYRICS) {
            lyricScrollPos = -1f;
            lyricFocusKey = Integer.MIN_VALUE;
            lyricScrollAnimActive = false;
            lyricFocusTop = -1;
        }
    }

    // ---- queue panel -------------------------------------------------------------

    private void buildQueue(boolean scrollToCurrent) {
        queueBuiltVersion = PlayerService.queueVersion;
        lastQueueVersion = PlayerService.queueVersion;
        lastQueueIndex = PlayerService.index;
        final List<InnerTube.Song> snapshot;
        final int curIndex;
        synchronized (PlayerService.queue) {
            snapshot = new ArrayList<>(PlayerService.queue);
            curIndex = PlayerService.index;
        }
        InnerTube.Song cur = PlayerService.currentSong();
        String from = cur == null ? ""
                : (cur.album != null && !cur.album.isEmpty() ? cur.album
                    : cur.artist == null ? "" : cur.artist);
        queueSub.setText(queueSelectMode
                ? (queueSelected.isEmpty()
                        ? "Ketuk lagu untuk memilih"
                        : queueSelected.size() + " dipilih \u2022 ketuk di sini untuk menghapus")
                : (from.isEmpty() ? "" : "Album: " + from));
        queueSub.setVisibility(queueSelectMode || !from.isEmpty()
                ? View.VISIBLE : View.GONE);
        boolean deletable = queueSelectMode
                && !queueSelected.isEmpty();
        queueSub.setClickable(deletable);
        queueSub.setFocusable(deletable);
        queueSub.setContentDescription(deletable
                ? "Hapus " + queueSelected.size()
                        + " lagu terpilih dari antrean"
                : queueSub.getText());
        int keepScroll = queueScroll.getScrollY();
        // Fokus TalkBack jangan hilang saat rebuild (sapuan4 L5).
        int a11yFocusIndex = -1;
        for (int i = 0; i < queueRows.getChildCount(); i++) {
            if (queueRows.getChildAt(i)
                    .isAccessibilityFocused()) {
                Object tag = queueRows.getChildAt(i).getTag();
                if (tag instanceof Integer) a11yFocusIndex = (Integer) tag;
                break;
            }
        }
        queueRows.removeAllViews();
        if (snapshot.isEmpty()) {
            TextView t = text("Antrean kosong.", 15, false, argb(0.80f));
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(28), 0, dp(28));
            queueRows.addView(t);
            return;
        }
        // Jendela 300 baris di sekitar lagu current: antrean
        // panjang tetap terjangkau tanpa ribuan view.
        int cap = Math.min(snapshot.size(), 300);
        int start = 0;
        if (snapshot.size() > cap && curIndex >= 0) {
            start = Math.max(0, Math.min(snapshot.size() - cap,
                    curIndex - cap / 3));
        }
        queueWindowStart = start;
        for (int i = start; i < start + cap; i++) {
            queueRows.addView(queueRow(snapshot.get(i), i, i == curIndex));
        }
        final int winStart = start;
        final int focusIdx = a11yFocusIndex;
        if (scrollToCurrent && curIndex >= 0) {
            queueScroll.post(() -> {
                int child = curIndex - winStart;
                if (child >= 0 && child < queueRows.getChildCount()) {
                    View row = queueRows.getChildAt(child);
                    queueScroll.scrollTo(0, Math.max(0, row.getTop() - dp(120)));
                }
            });
        } else {
            queueScroll.post(() -> queueScroll.scrollTo(0, keepScroll));
        }
        if (focusIdx >= 0) {
            queueRows.post(() -> {
                int child = focusIdx - winStart;
                if (child >= 0 && child < queueRows.getChildCount()) {
                    queueRows.getChildAt(child)
                            .performAccessibilityAction(
                                android.view.accessibility
                                    .AccessibilityNodeInfo
                                    .ACTION_ACCESSIBILITY_FOCUS,
                                null);
                }
            });
        }
    }

    private View queueRow(InnerTube.Song s, int index, boolean current) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));
        row.setTag(index);
        RoundedImageView cover = new RoundedImageView(this);
        cover.setRadius(dp(8));
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackgroundColor(0xFF2A2A2C);
        // v1.3.0 (Denny): queue cover/title/artist smaller.
        row.addView(cover, new LinearLayout.LayoutParams(dp(44), dp(44)));
        String url = thumbUrl(s.thumbnail, 120);
        if (!url.isEmpty()) {
            final String rowVid = s.videoId;
            ImageLoader.load(url, 120, bmp -> {
                if (bmp != null && rowVid != null
                        && rowVid.equals(s.videoId)) {
                    cover.setImageBitmap(bmp);
                }
            });
        }
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.leftMargin = dp(12);
        TextView t = text(s.title, 14.5f, false,
                current ? Ui.ACCENT : Color.WHITE);
        t.setTypeface(Ui.font(this, 700));
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        TextView a = text(displayArtist(s) + (s.explicit ? " \u2022 E" : ""), 12.5f, false,
                argb(0.80f));
        a.setSingleLine(true);
        a.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(t);
        meta.addView(a);
        row.addView(meta, metaLp);
        if (current) {
            EqView eq = new EqView(this);
            eq.setPlaying(PlayerService.playing);
            LinearLayout.LayoutParams eqLp = new LinearLayout.LayoutParams(dp(18), dp(16));
            eqLp.rightMargin = dp(10);
            row.addView(eq, eqLp);
        }
        TextView dur = text(s.durationSec > 0 ? fmt(s.durationSec) : "",
                13, false, argb(0.78f));
        row.addView(dur);
        boolean selected = queueSelectMode && queueSelected.contains(index);
        if (selected) row.setBackgroundColor(0x33FF2D55);
        TextView handle = text(queueSelectMode ? (selected ? "\u2713" : "\u25cb") : "\u2261", 19, false, selected ? Ui.ACCENT : argb(0.75f));
        handle.setPadding(dp(10), dp(6), dp(2), dp(6));
        row.addView(handle);

        row.setContentDescription(
                (current ? "Sedang diputar: " : "")
                        + s.title
                        + (s.artist == null || s.artist.isEmpty()
                                ? "" : ", " + s.artist)
                        + (s.durationSec > 0
                                ? ", " + fmt(s.durationSec) : "")
                        + (queueSelectMode
                                ? (selected ? ", terpilih"
                                        : ", tidak terpilih")
                                : ""));
        row.setSelected(current);
        // TalkBack: pindah/hapus tanpa drag (sapuan2 F9).
        row.setAccessibilityDelegate(
                new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(
                    View host,
                    android.view.accessibility
                            .AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                if (!queueSelectMode) {
                    info.addAction(new android.view.accessibility
                            .AccessibilityNodeInfo.AccessibilityAction(
                            A11Y_MOVE_UP, "Pindah ke atas"));
                    info.addAction(new android.view.accessibility
                            .AccessibilityNodeInfo.AccessibilityAction(
                            A11Y_MOVE_DOWN, "Pindah ke bawah"));
                    if (!current) {
                        info.addAction(new android.view.accessibility
                                .AccessibilityNodeInfo.AccessibilityAction(
                                A11Y_DELETE_QUEUE,
                                "Hapus dari antrean"));
                    }
                }
            }
            @Override public boolean performAccessibilityAction(
                    View host, int action, Bundle args) {
                if (PlayerService.queueVersion
                        != queueBuiltVersion) {
                    buildQueue(false);
                    return true;
                }
                if (action == A11Y_MOVE_UP && index > 0) {
                    PlayerService.moveQueueItem(index, index - 1);
                    buildQueue(false);
                    return true;
                }
                if (action == A11Y_MOVE_DOWN) {
                    PlayerService.moveQueueItem(index, index + 1);
                    buildQueue(false);
                    return true;
                }
                if (action == A11Y_DELETE_QUEUE
                        && index != PlayerService.index) {
                    PlayerService.removeQueueItem(index);
                    buildQueue(false);
                    return true;
                }
                return super.performAccessibilityAction(
                        host, action, args);
            }
        });
        cover.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        handle.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.setOnClickListener(v -> {
            if (dragRow != null) return;
            // Indeks basi: antrean berubah sejak dibangun,
            // jangan lompat/hapus lagu lain (sapuan3 G19).
            if (PlayerService.queueVersion != queueBuiltVersion) {
                queueSelected.clear();
                buildQueue(false);
                return;
            }
            if (queueSelectMode) {
                if (current) {
                    toast("Lagu yang sedang diputar tidak bisa dihapus");
                    return;
                }
                if (!queueSelected.remove(index)) queueSelected.add(index);
                buildQueue(false);
                return;
            }
            Intent i = new Intent(this, PlayerService.class)
                    .setAction(PlayerService.ACTION_JUMP)
                    .putExtra("index", index);
            startService(i);
        });
        row.setOnLongClickListener(v -> {
            if (queueSelectMode) return true;
            startQueueDrag(row, index);
            return true;
        });
        row.setOnTouchListener((v, e) -> {
            lastTouchRawY = e.getRawY();
            if (dragRow == row) {
                if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    moveQueueDrag(e.getRawY());
                    return true;
                }
                if (e.getAction() == MotionEvent.ACTION_UP
                        || e.getAction() == MotionEvent.ACTION_CANCEL) {
                    endQueueDrag();
                    return true;
                }
            }
            return false;
        });
        return row;
    }

    private void startQueueDrag(View row, int index) {
        if (dragRow != null) return;
        if (PlayerService.queueVersion != queueBuiltVersion) {
            buildQueue(false);
            return;
        }
        dragVersion = PlayerService.queueVersion;
        dragScrollComp = 0;
        synchronized (PlayerService.queue) {
            dragVid = index >= 0
                    && index < PlayerService.queue.size()
                    ? PlayerService.queue.get(index).videoId : "";
        }
        dragRow = row;
        dragFrom = index;
        dragTarget = index;
        dragRowHeight = row.getHeight();
        dragStartRawY = lastTouchRawY;
        row.setElevation(dp(12));
        row.setBackgroundColor(0x2EFFFFFF);
        row.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        ViewGroup p = (ViewGroup) row.getParent();
        while (p != null) {
            p.requestDisallowInterceptTouchEvent(true);
            p = p.getParent() instanceof ViewGroup ? (ViewGroup) p.getParent() : null;
        }
    }

    private void moveQueueDrag(float rawY) {
        if (dragRow == null || dragRowHeight <= 0) return;
        // Kompensasi auto-scroll: baris tetap di bawah jari.
        float dy = rawY - dragStartRawY + dragScrollComp;
        dragRow.setTranslationY(dy);
        int count = queueRows.getChildCount();
        int target = dragFrom + Math.round(dy / dragRowHeight);
        target = Math.max(queueWindowStart,
                Math.min(queueWindowStart + count - 1, target));
        if (target != dragTarget) {
            dragTarget = target;
            for (int i = 0; i < count; i++) {
                View child = queueRows.getChildAt(i);
                if (child == dragRow) continue;
                int qi = queueWindowStart + i;
                float shift = 0;
                if (dragFrom < qi && qi <= dragTarget) shift = -dragRowHeight;
                else if (dragTarget <= qi && qi < dragFrom) shift = dragRowHeight;
                child.animate().translationY(shift)
                        .setDuration(Ui.animMs(this, 160)).start();
            }
        }
        // Gentle edge auto-scroll while dragging.
        int[] loc = new int[2];
        queueScroll.getLocationOnScreen(loc);
        int top = loc[1], bottom = top + queueScroll.getHeight();
        int before = queueScroll.getScrollY();
        if (rawY < top + dp(56)) queueScroll.scrollBy(0, -dp(10));
        else if (rawY > bottom - dp(56)) queueScroll.scrollBy(0, dp(10));
        int scrolled = queueScroll.getScrollY() - before;
        if (scrolled != 0) {
            dragScrollComp += scrolled;
            dragRow.setTranslationY(
                    rawY - dragStartRawY + dragScrollComp);
        }
    }

    private void endQueueDrag() {
        if (dragRow == null) return;
        int from = dragFrom, to = dragTarget;
        dragRow = null;
        dragFrom = -1;
        dragTarget = -1;
        boolean valid = PlayerService.queueVersion == dragVersion;
        if (valid) {
            synchronized (PlayerService.queue) {
                valid = from >= 0
                        && from < PlayerService.queue.size()
                        && dragVid.equals(
                                PlayerService.queue.get(from).videoId);
            }
        }
        if (valid && from != to) {
            PlayerService.moveQueueItem(from, to);
        }
        buildQueue(false);
    }

    // ---- panel open / close (one joined cover animation) -------------------------

    // v1.2.9 (Denny video): lyrics/queue open-close was jerky,
    // cover/title/lyrics overlapped and jumped. Cause: four
    // independent animators (fly cover with overshoot resizing
    // via layout params, panel fade/slide, meta height, lower
    // height) plus a delayed lyrics spacer resize and
    // auto-scroll fighting the panel motion. Now ONE animator
    // with one interpolator drives every piece from the same
    // fraction; the fly cover moves by transform only (no
    // relayout), panel content is fully gone before the cover
    // lands on close, and the title block only fades in after
    // the cover has mostly passed it. No overlap, no jump.

    private void openPanel(int mode) {
        applyKeepScreen(); // pemutar + lirik satu flag
        // Panel di tengah morph sheet berebut transform
        // flyCover (mega PA#7).
        if (sheetMorphing || panelAnimating || finishing) return;
        if (panelMode != MODE_NONE) {
            switchPanel(mode);
            return;
        }
        Rect bigRect = rectInRoot(bigCover);
        savedBigCoverH = bigCover.getHeight();
        int lowerFrom = lower.getHeight();
        if (metaWrapFullHeight <= 0) metaWrapFullHeight = metaWrap.getHeight();
        int lowerTo = lowerHeightForPanel();
        panelMode = mode;
        applyPanelHeight();
        updateActionStates();
        showPanelContent(mode);
        if (mode == MODE_QUEUE) buildQueue(true);
        else if (lineViews.isEmpty()) renderLyrics();
        panel.setClipBounds(null);
        panel.setVisibility(View.VISIBLE);
        // v1.8.0: panel alpha 0 lama ikut menyembunyikan
        // smallCover (anak panel) sepanjang morph, thumbnail
        // blink muncul di akhir. Sekarang header+konten
        // fade terpisah, thumbnail crossfade dari flyCover.
        panel.setAlpha(1f);
        panel.setTranslationY(0f);
        if (panelHead != null) panelHead.setAlpha(0f);
        panelContent.setAlpha(0f);
        panelContent.setTranslationY(dp(10));
        smallCover.setAlpha(0f);
        Rect smallRect = new Rect(dp(26), insetTop + dp(16),
                dp(26) + dp(52), insetTop + dp(16) + dp(52));
        bigCover.setVisibility(View.INVISIBLE);
        // v1.7.6: cover bergerak memudar keluar, tidak hilang
        // seketika (patah bergerak->diam di frame pertama).
        if (motionView != null && motionView.getAlpha() > 0.01f) {
            motionView.animate().cancel();
            motionView.animate().alpha(0f).setDuration(200)
                    .withEndAction(() -> {
                        if (panelMode != MODE_NONE)
                            motionView.setVisibility(View.INVISIBLE);
                    }).start();
        } else if (motionView != null) {
            motionView.setVisibility(View.INVISIBLE);
        }
        if (motionFade != null) motionFade.setVisibility(View.INVISIBLE);
        if (motionPlayer != null) {
            try { motionPlayer.pause(); } catch (Throwable ignored) {}
        }
        // v1.5.9: final panel layout applied ONCE here, before
        // the first animated frame (panel alpha 0, meta drawn
        // translated up by exactly its height, seekbar at the
        // same absolute Y) -- the morph itself then moves by
        // transform/alpha only, no per-frame height relayout
        // of stage/panel/lyrics/lower.
        // Ruang metaWrap DIPERTAHANKAN (hanya fade ke
        // INVISIBLE): chipSeek tetap di Y cover persis dan
        // chipRow utuh di dalam bounds lower, bisa diklik.
        ViewGroup.LayoutParams mlp = metaWrap.getLayoutParams();
        mlp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        metaWrap.setLayoutParams(mlp);
        metaWrap.setVisibility(View.VISIBLE);
        metaWrap.setAlpha(1f);
        metaWrap.setTranslationY(0f);
        ViewGroup.LayoutParams llp = lower.getLayoutParams();
        llp.height = lowerTo;
        lower.setLayoutParams(llp);
        lower.setAlpha(1f);
        lower.setTranslationY(0f);
        panelLowerReveal = false;
        if (mode == MODE_LYRICS) snapLyricsToActive();
        panelAnimating = true;
        animatePanel(true, bigRect, smallRect, 0, dp(9),
                fadedCover, rawCover, lowerFrom, lowerTo, () -> {
                    smallCover.setAlpha(1f);
                    if (panelHead != null) panelHead.setAlpha(1f);
                    panelContent.setAlpha(0f);
                    panelContent.setTranslationY(dp(10));
                    panelContent.animate().alpha(1f).translationY(0f)
                            .setDuration(200)
                            .setInterpolator(new PathInterpolator(
                                    0.4f, 0f, 0.2f, 1f)).start();
                    metaWrap.setVisibility(View.INVISIBLE);
                    metaWrap.setAlpha(0f);
                    metaWrap.setTranslationY(0f);
                    panelAnimating = false;
                    if (panelMode == MODE_LYRICS) scheduleHideControls();
                });
    }

    private void closePanel() {
        if (panelAnimating || panelMode == MODE_NONE) return;
        Rect smallRect = rectInRoot(smallCover);
        int bigH = savedBigCoverH > 0
                ? Math.min(stage.getWidth(), savedBigCoverH)
                : Math.min(stage.getWidth(),
                        Math.max(dp(120),
                                stage.getHeight() - metaWrapFullHeight));
        int metaFull = metaWrapFullHeight > 0
                ? metaWrapFullHeight : dp(224);
        // Controls auto-hidden (lower height 0): restore the
        // panel geometry in one layout step, keep the active
        // lyric line at its screen Y, and fade/slide the
        // controls back in the morph's last phase instead of
        // popping the seekbar in at tap time.
        // v1.6.0: geometri tidak diubah saat auto-hide, jadi
        // tidak ada penyesuaian scroll seketika (akar lompat).
        panelLowerReveal = lowerHidden || lowerAnimating
                || lower.getAlpha() < 0.99f;
        setPanelHeight(panelHeightShown());
        ViewGroup.LayoutParams clp = lower.getLayoutParams();
        if (clp.height != lowerHeightForPanel()) {
            clp.height = lowerHeightForPanel();
            lower.setLayoutParams(clp);
        }
        int lowerFrom = lowerHeightForPanel();
        int lowerTo = lowerHeightForNone();
        Rect bigRect = new Rect(0, 0, stage.getWidth(), bigH);
        panelMode = MODE_NONE;
        if (lyricsSourceChip != null)
            lyricsSourceChip.setVisibility(View.INVISIBLE);
        updateChipVisibility();
        applyKeepScreen();
        updateActionStates();
        handler.removeCallbacks(hideControlsRunnable);
        lowerHidden = false;
        lowerAnimating = false;
        lowerShowTarget = true;
        lowerAnimToken++;
        if (lowerAnimator != null) lowerAnimator.cancel();
        panel.setClipBounds(null);
        lower.setClipChildren(false); // v1.8.1 meta morph overlap cover
        lower.setClipToPadding(false);
        lower.setVisibility(View.VISIBLE);
        lower.setAlpha(panelLowerReveal ? 0f : 1f);
        lower.setTranslationY(0f); // fade saja, tidak geser/kepotong
        // Meta drawn translated up over the stage (height 0 in
        // layout), fading in only after the panel is gone --
        // panel header title and meta title never coexist.
        ViewGroup.LayoutParams mlp = metaWrap.getLayoutParams();
        mlp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        metaWrap.setLayoutParams(mlp);
        metaWrap.setVisibility(View.VISIBLE);
        metaWrap.setAlpha(0f);
        metaWrap.setTranslationY(0f);
        panelAnimating = true;
        // v1.7.6: smallCover memudar di fase awal animator,
        // tidak pop hilang saat tap tutup.
        animatePanel(false, smallRect, bigRect, dp(9), 0,
                rawCover, fadedCover, lowerFrom, lowerTo, () -> {
                    bigCover.setVisibility(View.VISIBLE);
                    if (motionFade != null && motionPlayer != null) motionFade.setVisibility(View.VISIBLE); // v1.8.0
                    if (motionView != null) {
                        motionView.setVisibility(View.VISIBLE);
                        motionView.setAlpha(0f);
                        motionView.animate().cancel();
                        motionView.animate().alpha(1f)
                                .setDuration(260).start();
                        if (motionPlayer != null && resumed
                                && PlayerService.playing
                                && SettingsActivity
                                        .coverMotionEnabled(this)
                                && !AudioFx.isOfflineMode(this)) {
                            try { motionPlayer.start(); }
                            catch (Throwable ignored) {}
                        }
                    }
                    panel.setVisibility(View.INVISIBLE);
                    panel.setAlpha(1f);
                    panel.setTranslationY(0f);
                    panelContent.setAlpha(1f);
                    panelContent.setTranslationY(0f);
                    // One layout step back to cover geometry;
                    // title/seekbar absolute positions are
                    // identical before/after, so no jump.
                    metaWrap.setAlpha(1f);
                    metaWrap.setTranslationY(0f);
                    ViewGroup.LayoutParams m2 =
                            metaWrap.getLayoutParams();
                    m2.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                    metaWrap.setLayoutParams(m2);
                    ViewGroup.LayoutParams l2 =
                            lower.getLayoutParams();
                    l2.height = lowerTo;
                    lower.setLayoutParams(l2);
                    lower.setAlpha(1f);
                    lower.setTranslationY(0f);
                    panelLowerReveal = false;
                    panelAnimating = false;
                    restoreSpacers(); // v1.8.0
                    updatePreview(lyricClockPos());
                });
    }

    /**
     * The single joined panel animation. f is the eased
     * fraction; every moving piece derives from it.
     */
    /** Uniform-scale cover morph transform at fraction f. */
    private void applyFlyTransform(Rect from, Rect to,
                                   int layoutLeft, int layoutTop,
                                   int layoutW, int layoutH, float f,
                                   float radiusFrom, float radiusTo) {
        float w = from.width() + (to.width() - from.width()) * f;
        float h = from.height() + (to.height() - from.height()) * f;
        float scale = w / Math.max(1, layoutW);
        float scaleY = h / Math.max(1, layoutH); // v1.8.0 pas rect tujuan
        float cx = from.centerX() + (to.centerX() - from.centerX()) * f;
        float cy = from.centerY() + (to.centerY() - from.centerY()) * f;
        flyCover.setScaleX(scale);
        flyCover.setScaleY(scaleY);
        flyCover.setTranslationX(cx - layoutW * scale / 2f - layoutLeft);
        flyCover.setTranslationY(cy - layoutH * scaleY / 2f - layoutTop);
        float r = (radiusFrom + (radiusTo - radiusFrom) * f)
                / Math.max(0.05f, scale);
        // v1.7.7: invalidateOutline tiap frame memaksa
        // layer cover digambar ulang = patah; kuantisasi.
        if (Math.abs(r - flyRadiusPx) > 0.75f || f <= 0f || f >= 1f) {
            flyRadiusPx = r;
            flyCover.invalidateOutline();
        }
    }

    private void animatePanel(boolean opening, Rect from, Rect to,
                              float radiusFrom, float radiusTo,
                              Bitmap bmpFrom, Bitmap bmpTo,
                              int lowerFrom, int lowerTo,
                              Runnable onLand) {
        // v1.5.9: ONE animator, transform/alpha only. Layout
        // geometry was applied once by open/closePanel; no
        // per-frame LayoutParams, so stage/panel/lyrics/lower
        // never remeasure and hardware layers stay cached.
        // Token first: cancelling the old animator fires its
        // onAnimationEnd, which must not run its onLand.
        final int token = ++panelAnimToken;
        if (panelAnimator != null) panelAnimator.cancel();
        flyCover.animate().cancel();
        panelContent.animate().cancel();
        preview.animate().cancel();
        // Fly cover: laid out at the BIG rect and scaled down
        // by transform, feathered-edge bitmap baked once,
        // outline clip for the corner radius, hardware layer.
        final int layoutW = Math.max(from.width(), to.width());
        final int layoutH = Math.max(from.height(), to.height());
        final int layoutLeft = Math.min(from.left, to.left);
        final int layoutTop = Math.min(from.top, to.top);
        flyCover.setBlendBitmaps(null, null);
        Bitmap feathered = featheredCover();
        flyCover.setImageBitmap(feathered != null
                ? feathered : bmpFrom);
        flyCover.setBackgroundColor(Color.TRANSPARENT);
        flyCover.setRadius(0f);
        flyCover.setClipToOutline(true);
        flyCover.setOutlineProvider(
                new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v,
                    android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(),
                        v.getHeight(), flyRadiusPx);
            }
        });
        flyCover.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        FrameLayout.LayoutParams flp =
                (FrameLayout.LayoutParams) flyCover.getLayoutParams();
        flp.leftMargin = layoutLeft;
        flp.topMargin = layoutTop;
        flp.width = Math.max(1, layoutW);
        flp.height = Math.max(1, layoutH);
        flyCover.setLayoutParams(flp);
        flyCover.setPivotX(0f);
        flyCover.setPivotY(0f);
        // Apply the f=0 transform BEFORE showing, so the first
        // frame is already exactly on the source cover.
        applyFlyTransform(from, to, layoutLeft, layoutTop,
                layoutW, layoutH, 0f, radiusFrom, radiusTo);
        flyCover.setAlpha(1f);
        flyCover.setVisibility(View.VISIBLE);
        // v1.7.7: TANPA hardware layer paksa di panel/lower --
        // alpha anak (smallCover/meta) menginvalidasi layer
        // besar tiap frame. Alpha/translation node HW sudah
        // transform/alpha saja tanpa redraw subtree.
        panelAnimator = ValueAnimator.ofFloat(0f, 1f);
        panelAnimator.setDuration(PANEL_ANIM_MS);
        panelAnimator.setInterpolator(
                new PathInterpolator(0.4f, 0f, 0.2f, 1f)); // FastOutSlowIn
        panelAnimator.addUpdateListener(a -> {
            if (token != panelAnimToken) return;
            float f = (Float) a.getAnimatedValue();
            applyFlyTransform(from, to, layoutLeft, layoutTop,
                    layoutW, layoutH, f, radiusFrom, radiusTo);
            // v1.7.6 (Denny video): fase lama berurutan dengan
            // CELAH (meta hilang 35%, panel baru masuk 45%;
            // panel hilang 40%, meta baru balik 60%) -> di
            // tengah hanya cover kotak melayang = patah/dobel.
            // Sekarang fase tumpang-tindih crossfade mulus dan
            // smallCover ikut crossfade di ujung morph.
            if (opening) {
                // v1.7.8 BitChord: konten panel ditahan sampai
                // cover selesai menyusut, baru fade-in 200ms.
                panelContent.setAlpha(0f);
                panelContent.setTranslationY(dp(10));
                float mf = Math.max(0f, Math.min(1f, f / 0.5f));
                metaWrap.setAlpha(1f - mf * mf * (3f - 2f * mf));
                float sf = Math.max(0f, Math.min(1f,
                        (f - 0.7f) / 0.3f));
                float sfe = sf * sf * (3f - 2f * sf);
                smallCover.setAlpha(sfe);
                if (panelHead != null) panelHead.setAlpha(sfe);
            } else {
                float pf = Math.max(0f, Math.min(1f, f / 0.3f)); // konten pergi duluan
                panelContent.setAlpha(1f - pf * pf * (3f - 2f * pf));
                panelContent.setTranslationY(dp(10) * pf);
                float mf = Math.max(0f, Math.min(1f,
                        (f - 0.4f) / 0.55f));
                metaWrap.setAlpha(mf * mf * (3f - 2f * mf));
                float sf = Math.max(0f, Math.min(1f, f / 0.3f));
                float sfe = 1f - sf * sf * (3f - 2f * sf);
                smallCover.setAlpha(sfe);
                if (panelHead != null) panelHead.setAlpha(sfe);
                if (panelLowerReveal) {
                    float lf = Math.max(0f, Math.min(1f,
                            (f - 0.55f) / 0.45f));
                    lf = lf * lf * (3f - 2f * lf);
                    lower.setAlpha(lf);
                    lower.setTranslationY(0f);
                }
            }
        });
        panelAnimator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (token != panelAnimToken) return;
                if (onLand != null) onLand.run();
                // Same-frame swap onto the landed cover: the
                // old 90ms crossfade drew feathered+solid
                // covers together (ghost/double) and could be
                // interrupted by the next tap, hiding the fly
                // cover mid-morph.
                flyCover.setVisibility(View.GONE);
                flyCover.setLayerType(View.LAYER_TYPE_NONE, null);
                flyCover.setAlpha(1f);
                flyCover.setScaleX(1f);
                flyCover.setScaleY(1f);
                flyCover.setTranslationX(0f);
                flyCover.setTranslationY(0f);
            }
        });
        // v1.7.7: mulai frame berikutnya, layout panel/lower
        // yang diterapkan sekali di tap selesai dulu --
        // frame pertama animasi tidak drop (patah di awal).
        flyCover.postOnAnimation(() -> {
            if (token == panelAnimToken) panelAnimator.start();
        });
    }

    private void switchPanel(int mode) {
        if (sheetMorphing || panelAnimating) return;
        final int token = ++switchPanelToken;
        // v1.7.6 (Denny video): ganti lirik<->antrean dulu
        // konten lama hilang seketika + baru fade dari kosong
        // = flash patah. Sekarang crossfade keluar 130ms lalu
        // masuk, header cover/judul tetap diam.
        // v1.7.7: bangun konten tujuan SEBELUM fade keluar,
        // bukan di tengah crossfade (hitch buildQueue/render).
        if (mode == MODE_QUEUE) buildQueue(true);
        else if (lineViews.isEmpty()) renderLyrics();
        panelAnimating = true;
        panelContent.animate().cancel();
        panelContent.animate().alpha(0f).translationY(dp(8))
                .setDuration(130)
                .setInterpolator(new PathInterpolator(
                        0.32f, 0.72f, 0.24f, 1f))
                .withEndAction(() -> {
                    if (finishing || token != switchPanelToken) return;
                    panelAnimating = false;
                    switchPanelNow(mode);
                }).start();
    }

    private void switchPanelNow(int mode) {
        panelMode = mode;
        applyPanelHeight();
        updateActionStates();
        showPanelContent(mode);
        if (mode == MODE_LYRICS) {
            showControls(true);
        } else if (lowerHidden || lowerAnimating) {
            // Slide controls back with the switch instead of
            // resetControls popping the seekbar in instantly.
            handler.removeCallbacks(hideControlsRunnable);
            animateLower(true);
        } else {
            resetControls();
        }
        // Antrean sudah dibangun switchPanel sebelum fade;
        // jangan bangun dua kali (mega PA#20).
        if (mode != MODE_QUEUE) {
            // Rebuilding ~100 lyric views on every switch was
            // tap lag + scroll reset; reuse when already built.
            if (lineViews.isEmpty()) renderLyrics();
            snapLyricsToActive();
        }
        panelContent.animate().cancel();
        panelContent.setAlpha(0f);
        panelContent.setTranslationY(dp(12));
        panelContent.animate().alpha(1f).translationY(0).setDuration(260)
                .setInterpolator(new PathInterpolator(0.32f, 0.72f, 0.24f, 1f))
                .start();
    }

    private void showPanelContent(int mode) {
        lyricsScroll.setVisibility(mode == MODE_LYRICS ? View.VISIBLE : View.INVISIBLE);
        queueBox.setVisibility(mode == MODE_QUEUE ? View.VISIBLE : View.GONE);
        // v1.6.6 (Denny foto antrean): INVISIBLE tetap makan
        // tempat, bintang bergeser jauh dari titik tiga.
        // GONE: bintang mepet titik tiga di antrean, dan
        // mepet bagikan di lirik (posisi kanan sama).
        panelShareBtn.setVisibility(
                mode == MODE_LYRICS ? View.VISIBLE : View.GONE);
        panelDotsBtn.setVisibility(
                mode == MODE_QUEUE ? View.VISIBLE : View.GONE);
        if (lyricsSourceChip != null) {
            lyricsSourceChip.setVisibility(
                    mode == MODE_LYRICS ? View.VISIBLE : View.INVISIBLE);
        }
        updateChipVisibility();
    }

    private void updateChipVisibility() {
        // Chip hanya klik/fokus di halaman lirik; di cover
        // tak terlihat tidak menelan sentuhan/TalkBack.
        boolean on = panelMode == MODE_LYRICS;
        chipRowView.setClickable(on);
        chipRowView.setFocusable(on);
        chipRowView.setImportantForAccessibility(on
                ? View.IMPORTANT_FOR_ACCESSIBILITY_YES
                : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        updateLyricsSourceChip();
    }

    private static String cleanShare(String s) {
        if (s == null) return "";
        return s.replaceAll("[\\r\\n\\t\\p{Cc}]+", " ").trim();
    }
    private static String shareText(InnerTube.Song cur) {
        String artist = cleanShare(InnerTube.cleanArtistText(
                cur.artist == null ? "" : cur.artist,
                cur.artistId == null ? "" : cur.artistId));
        return cleanShare(cur.title)
                + (artist.isEmpty() ? "" : " \u2014 " + artist)
                + "\nhttps://music.youtube.com/watch?v="
                + android.net.Uri.encode(nz(cur.videoId));
    }

    private void shareCurrent() {
        InnerTube.Song cur = PlayerService.currentSong();
        if (cur == null) return;
        String text = shareText(cur);
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text);
        try {
            startActivity(Intent.createChooser(send, "Bagikan"));
        } catch (Exception e) {
            toast("Bagikan tidak tersedia");
        }
    }

    // ---- lyrics auto-hide + interlude dots (v1.1.0) ----------------------------

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (panelMode == MODE_LYRICS) {
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                lyricsTouchDownX = e.getX();
                lyricsTouchDownY = e.getY();
                lyricsSwipeShown = false;
                if (!lowerHidden) {
                    // Kontrol sedang tampil: sentuhan hanya
                    // me-restart hitungan 5 dtk seperti dulu.
                    hideTimerArmedAt = System.currentTimeMillis();
                    showControls(true);
                }
            } else if (action == MotionEvent.ACTION_MOVE) {
                if (!lowerHidden) {
                    long now = System.currentTimeMillis();
                    if (now - hideTimerArmedAt > 1000) {
                        hideTimerArmedAt = now;
                        showControls(true);
                    }
                } else if (!lyricsSwipeShown) {
                    // Kontrol tersembunyi: hanya geser ke
                    // bawah (jari turun, dominan vertikal)
                    // yang memunculkan pemutar; geser ke
                    // atas / ketuk tidak memunculkannya.
                    float dy = e.getY() - lyricsTouchDownY;
                    float dx = e.getX() - lyricsTouchDownX;
                    if (dy > dp(28) && dy > Math.abs(dx)) {
                        lyricsSwipeShown = true;
                        hideTimerArmedAt =
                                System.currentTimeMillis();
                        showControls(true);
                    }
                }
            }
        }
        return super.dispatchTouchEvent(e);
    }

    /** Dialog pemutar menahan auto-hide kontrol lirik. */
    private void holdControlsForDialog(Dialog d) {
        handler.removeCallbacks(hideControlsRunnable);
        if (panelMode == MODE_LYRICS) showControls(false);
        if (d != null) {
            d.setOnDismissListener(x -> scheduleHideControls());
        }
    }

    private void scheduleHideControls() {
        handler.removeCallbacks(hideControlsRunnable);
        if (panelMode == MODE_LYRICS) {
            handler.postDelayed(hideControlsRunnable, 5000);
        }
    }

    private void showControls(boolean restartTimer) {
        // Only (re)start when hidden or heading to hide; a
        // touch stream must not restart the show animation.
        if (lowerHidden || (lowerAnimating && !lowerShowTarget)) {
            animateLower(true);
        }
        if (restartTimer) scheduleHideControls();
    }

    private void hideControls() {
        if (panelMode != MODE_LYRICS || lowerHidden || finishing
                || panelAnimating
                || (lowerAnimating && !lowerShowTarget)) return;
        animateLower(false);
    }

    /** Fade the whole bottom control block; header stays. */
    private void animateLower(boolean show) {
        // Denny 2026-12-26: kontrol hilang lalu muncul lagi
        // kepotong/bergeser. Akarnya tinggi lower dianimasikan
        // penuh<->0 + clipChildren: blok kontrol meluncur
        // melewati tepi lower/layar dan chip keluar bounds.
        // Sekarang geometri BEKU persis mode cover: hanya
        // alpha yang berubah, tidak ada relayout, clip, atau
        // geser; letak kontrol sebelum/sesudah sama persis.
        final int token = ++lowerAnimToken;
        if (lowerAnimator != null) lowerAnimator.cancel();
        lowerShowTarget = show;
        lowerHidden = !show;
        lowerAnimating = true;
        lower.setClipChildren(false);
        lower.setClipToPadding(false);
        panel.setClipBounds(null);
        final float fromA = lower.getAlpha();
        final float toA = show ? 1f : 0f;
        ViewGroup.LayoutParams lp = lower.getLayoutParams();
        int h = lowerHeightForPanel();
        if (lp.height != h) {
            lp.height = h;
            lower.setLayoutParams(lp);
        }
        lower.setTranslationY(0f);
        lower.setVisibility(View.VISIBLE);
        // Panel lirik memanjang/menyusut seiring fade kontrol:
        // kontrol hilang -> lirik memenuhi area bawah;
        // kontrol tampil -> panel kembali tepat di atas
        // chipSeek sehingga Lirik oleh bisa diklik. Hanya
        // tepi bawah viewport yang bergerak, baris tampil
        // dan letak kontrol tidak bergeser/kepotong.
        final int panelFrom = panel != null
                && panel.getLayoutParams() != null
                && panel.getLayoutParams().height > 0
                ? panel.getLayoutParams().height
                : (show ? panelHeightHidden() : panelHeightShown());
        final int panelTo = show ? panelHeightShown()
                : panelHeightHidden();
        lowerAnimator = ValueAnimator.ofFloat(0f, 1f);
        lowerAnimator.setDuration(380);
        lowerAnimator.setInterpolator(
                new PathInterpolator(0.32f, 0.72f, 0.24f, 1f));
        final int[] lastPanelQ = {-1};
        lowerAnimator.addUpdateListener(a -> {
            if (token != lowerAnimToken) return;
            float f = (Float) a.getAnimatedValue();
            lower.setAlpha(fromA + (toA - fromA) * f);
            lower.setTranslationY(0f);
            if (panelMode == MODE_LYRICS) {
                // Tampil: panel menyusut lebih dulu supaya
                // chip cepat bebas sentuhan. Hilang: panel
                // memanjang mengikuti fade kontrol.
                // Tinggi dikuantisasi 10dp supaya relayout
                // panel tidak tiap frame (mega PA#21);
                // geometri akhir persis sama.
                float pf = show ? Math.min(1f, f / 0.65f) : f;
                int ph = Math.round(
                        panelFrom + (panelTo - panelFrom) * pf);
                int step = Math.max(1, dp(10));
                int q = pf >= 1f ? panelTo
                        : Math.round(ph / (float) step) * step;
                if (q != lastPanelQ[0]) {
                    lastPanelQ[0] = q;
                    setPanelHeight(q);
                }
            }
        });
        lowerAnimator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (token != lowerAnimToken) return;
                lowerAnimating = false;
                lower.setAlpha(show ? 1f : 0f);
                lower.setTranslationY(0f);
                lower.setVisibility(show
                        ? View.VISIBLE : View.INVISIBLE);
                if (panelMode == MODE_LYRICS) {
                    setPanelHeight(show ? panelHeightShown()
                            : panelHeightHidden());
                }
            }
        });
        lowerAnimator.start();
    }

    /** Header+lyrics exactly as before auto-hide (v1.1.3). */
    private void restorePanelState() {
        if (panelMode == MODE_NONE) return;
        panel.animate().cancel();
        panelContent.animate().cancel();
        panel.setVisibility(View.VISIBLE);
        panel.setAlpha(1f);
        panel.setTranslationY(0f);
        if (panelHead != null) panelHead.setAlpha(1f);
        smallCover.setAlpha(1f);
        panelContent.setAlpha(1f);
        panelContent.setTranslationY(0f);
        showPanelContent(panelMode);
    }

    /** Restore controls immediately (leaving lyrics mode). */
    private void resetControls() {
        handler.removeCallbacks(hideControlsRunnable);
        lowerAnimToken++;
        if (lowerAnimator != null) lowerAnimator.cancel();
        lowerHidden = false;
        lowerAnimating = false;
        lowerShowTarget = true;
        panel.setClipBounds(null);
        // v1.5.8: auto-hide kini mengubah tinggi lower ke 0,
        // jadi reset wajib mengembalikannya ke tinggi panel
        // (atau cover) -- kalau tidak, blok kontrol hilang
        // permanen setelah keluar dari mode lirik.
        if (!panelAnimating) {
            ViewGroup.LayoutParams lp = lower.getLayoutParams();
            int h = panelMode == MODE_NONE
                    ? lowerHeightForNone() : lowerHeightForPanel();
            if (lp.height != h) {
                lp.height = h;
                lower.setLayoutParams(lp);
            }
        }
        lower.setAlpha(1f);
        lower.setTranslationY(0f);
        lower.setVisibility(View.VISIBLE);
        if (panelMode != MODE_NONE) setPanelHeight(panelHeightShown());
        restoreSpacers(); // v1.6.4
        restorePanelState();
    }

    // v1.2.9: interlude dots live inline in the lyrics list;
    // panel motion is the single animatePanel() above.

    private Rect rectInRoot(View v) {
        int[] rootLoc = new int[2];
        int[] loc = new int[2];
        root.getLocationOnScreen(rootLoc);
        v.getLocationOnScreen(loc);
        int left = loc[0] - rootLoc[0];
        int top = loc[1] - rootLoc[1];
        return new Rect(left, top, left + v.getWidth(), top + v.getHeight());
    }

    private void updateActionStates() {
        setActionState(actLyrics, icoLyrics, panelMode == MODE_LYRICS, 0.18f);
        setActionState(actQueue, icoQueue, panelMode == MODE_QUEUE, 0.22f);
        if (actLyrics != null) actLyrics.setContentDescription(
                panelMode == MODE_LYRICS
                        ? "Lirik, terbuka" : "Lirik");
        if (actQueue != null) actQueue.setContentDescription(
                panelMode == MODE_QUEUE
                        ? "Antrean, terbuka" : "Antrean");
        updateModeButtons(lastShuffle, lastRepeat);
    }

    private void updateModeButtons(boolean shuffle, int repeat) {
        lastShuffle = shuffle;
        lastRepeat = repeat;
        setActionState(actShuffle, icoShuffle, shuffle, 0.20f);
        setActionState(actRepeat, icoRepeat, repeat > 0, 0.20f);
        if (actRepeat != null) {
            actRepeat.setContentDescription(repeat == 0
                    ? "Ulangi: mati" : repeat == 1
                            ? "Ulangi: semua" : "Ulangi: lagu ini");
        }
        if (actShuffle != null) {
            actShuffle.setContentDescription(
                    shuffle ? "Acak: aktif" : "Acak: mati");
        }
        repeatOne.setVisibility(repeat == 2 ? View.VISIBLE : View.GONE);
    }

    private void setActionState(FrameLayout btn, IconView icon, boolean on,
                                float bgAlpha) {
        if (btn != null) btn.setSelected(on);
        if (on) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(argb(bgAlpha));
            bg.setCornerRadius(dp(999));
            // Oval jauh lebih kecil dari tombolnya.
            btn.setBackground(new android.graphics.drawable.InsetDrawable(
                    bg, dp(9), dp(7), dp(9), dp(7)));
            icon.setIconColor(contrastSafe(
                    lighten(dyn1, 0.35f), 3.0));
        } else {
            btn.setBackground(null);
            boolean dimmable = btn == actShuffle || btn == actRepeat;
            icon.setIconColor(withAlpha(contrastSafe(
                    lighten(dyn2, 0.25f), 3.0),
                    dimmable ? 0.82f : 0.98f));
        }
    }

    // ---- swipe down to close -----------------------------------------------------

    private boolean onSwipeTouch(View v, MotionEvent e) {
        if (finishing) return false;
        // Animator morph sedang jalan: jangan mulai stream
        // sentuh baru yang melawan transform-nya. Drag yang
        // sedang berjalan dikecualikan (ia sendiri yang
        // menyalakan sheetMorphing).
        if (sheetMorphing && !swipeDragging) return false;
        if ((panelMode != MODE_NONE || panelAnimating) && v != grabTouch) {
            return false; // panel scrolls; only the grabber still taps
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                swipePointerId = e.getPointerId(0);
                swipeStartY = e.getRawY();
                swipeStartX = e.getRawX();
                swipeDy = 0;
                swipeStartAt = System.currentTimeMillis();
                swipeTracking = true;
                swipeDragging = false;
                return true; // consume, or MOVE/UP never arrive
            case MotionEvent.ACTION_MOVE: {
                if (!swipeTracking) return false;
                int pi = e.findPointerIndex(swipePointerId);
                if (pi < 0) return false;
                float dy = e.getRawY(pi) - swipeStartY;
                float dx = e.getRawX(pi) - swipeStartX;
                int slop = ViewConfiguration.get(this).getScaledTouchSlop();
                if (!swipeDragging && panelMode == MODE_NONE
                        && dy > slop && dy > Math.abs(dx)) {
                    swipeDragging = true;
                    // Persiapan morph yang sama persis dengan
                    // animasi buka/tutup (mock/video), jadi
                    // drag dan lepas jari satu gerakan.
                    prepareSheetMorph(true,
                            getResources().getDisplayMetrics()
                                    .widthPixels,
                            getResources().getDisplayMetrics()
                                    .heightPixels);
                }
                if (swipeDragging) {
                    swipeDy = Math.max(0, dy);
                    // Drag menggerakkan fraksi morph yang sama
                    // persis dengan animasi buka/tutup, jadi
                    // lepas jari melanjutkan gerakan yang sama
                    // tanpa lompat transform. sheetMorphing
                    // menahan refresh/lirik menggambar ulang
                    // hardware layer selama drag.
                    sheetMorphing = true;
                    sheetFraction = Math.max(0f, Math.min(1f,
                            1f - swipeDy / dp(300)));
                    applySheetFraction(sheetFraction,
                            getResources().getDisplayMetrics()
                                    .widthPixels,
                            getResources().getDisplayMetrics()
                                    .heightPixels);
                    return true;
                }
                return false;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                boolean cancelled = e.getActionMasked()
                        == MotionEvent.ACTION_CANCEL;
                swipePointerId = -1;
                if (!swipeDragging) {
                    swipeTracking = false;
                    // Plain tap on the grabber closes; elsewhere ignore.
                    if (v == grabTouch && !cancelled) {
                        closeToPrevious();
                    }
                    return true;
                }
                swipeDragging = false;
                swipeTracking = false;
                long dt = Math.max(1, System.currentTimeMillis() - swipeStartAt);
                float velocity = swipeDy / dt * 1000f; // px per second
                // Cancel = snap-back, bukan menutup (F8).
                if (!cancelled
                        && (swipeDy > dp(110) || velocity > dp(900))) {
                    finishing = true;
                    // Lanjut morph tutup dari fraksi drag
                    // berjalan (sheetMorphing masih true),
                    // tanpa reset transform di antaranya.
                    morphSheet(false, () -> {
                        finish();
                        overridePendingTransition(0, 0);
                    });
                } else {
                    // Snap-back lewat morph yang sama ke
                    // full-screen, dari fraksi drag berjalan.
                    morphSheet(true, null);
                }
                swipeDy = 0;
                return true;
            }
            default:
                return false;
        }
    }

    // ---- actions -----------------------------------------------------------------

    private void togglePlay() {
        PlayerService svc = PlayerService.instance;
        if (svc != null) svc.toggle();
        else startService(new Intent(this, PlayerService.class)
                .setAction(PlayerService.ACTION_TOGGLE));
        // Optimistic morph so the glyph swaps with the press
        // spring instead of up to 250ms later on the next poll.
        // refresh() stays authoritative: if the service did not
        // actually toggle, the next poll morphs it back.
        if (!lastBuffering) {
            lastPlaying = !lastPlaying;
            morphPlayIcon(lastPlaying);
        }
    }

    private void next() {
        PlayerService svc = PlayerService.instance;
        if (svc != null) svc.next(true);
        else startService(new Intent(this, PlayerService.class)
                .setAction(PlayerService.ACTION_NEXT));
    }

    private void prev() {
        PlayerService svc = PlayerService.instance;
        if (svc != null) svc.prev();
        else startService(new Intent(this, PlayerService.class)
                .setAction(PlayerService.ACTION_PREV));
    }

    private void seekToMs(int ms) {
        // v1.8.0: clock snap eksplisit saat seek (termasuk
        // tap baris lirik / seek saat pause).
        long nowS = SystemClock.elapsedRealtime();
        clockPos = ms; clockTargetPos = ms;
        clockTargetAt = nowS; clockAt = nowS;
        PlayerService svc = PlayerService.instance;
        if (svc != null) svc.seekTo(ms);
        else startService(new Intent(this, PlayerService.class)
                .setAction(PlayerService.ACTION_SEEK)
                .putExtra("positionMs", ms));
    }

    private void sendModes(boolean shuffle, int repeat, boolean autoplay) {
        modesSentAt = SystemClock.elapsedRealtime();
        // Service is already running; startService is enough and safe.
        startService(new Intent(this, PlayerService.class)
                .setAction(PlayerService.ACTION_SET_MODES)
                .putExtra("shuffle", shuffle)
                .putExtra("repeat", repeat)
                .putExtra("autoplay", autoplay));
    }

    private void toggleFavorite() {
        InnerTube.Song cur = PlayerService.currentSong();
        if (cur == null) return;
        boolean fav = !NativeData.isFavorite(this, cur.videoId);
        NativeData.setFavorite(this, cur.toJson().toString(), fav);
        // Verifikasi hasil tulis: gagal = bintang rollback,
        // tanpa handback/toast sukses palsu.
        boolean actual = NativeData.isFavorite(this, cur.videoId);
        lastFav = actual;
        starIcon.setFilled(actual);
        panelStarIcon.setFilled(actual);
        updateFavoriteA11y(actual);
        if (actual != fav) {
            toast("Favorit gagal disimpan");
            return;
        }
        try {
            JSONObject action = new JSONObject()
                    .put("type", "favoritesChanged")
                    .put("song", cur.toJson())
                    .put("fav", fav);
            NativeData.setPendingWebAction(action.toString());
        } catch (Exception ignored) {}
        toast(fav ? "Ditambah ke favorit" : "Dihapus dari favorit");
    }

    private void updateLyricsSourceChip() {
        if (lyricsSourceChip == null) return;
        String src = lyrics != null && lyrics.source != null
                && !lyrics.source.isEmpty() ? lyrics.source : "otomatis";
        lyricsSourceChip.setText("Lirik oleh " + src);
        if (chipRowView != null) {
            chipRowView.setContentDescription(
                    "Lirik oleh " + src + ". Ketuk untuk ganti sumber");
        }
    }

    /**
     * v1.4.5 pilih sumber lirik; v1.6.6 (Denny, contoh
     * disetujui): melayang di tengah, frosted transparan,
     * tanpa ikon, tulisan mepet pinggir kiri (tidak ada
     * kolom kosong bekas ikon), judul + tulisan bawahnya,
     * tulisan di bawah tiap item hanya di popup ini.
     */
    private void showLyricsSourcePicker() {
        showLyricsSourcePicker(false);
    }

    private void showLyricsSourcePicker(boolean retryFailed) {
        showLyricsSourcePicker(retryFailed, "");
    }

    private void showLyricsSourcePicker(boolean retryFailed,
                                        String retrySource) {
        final InnerTube.Song playing = PlayerService.currentSong();
        if (playing == null) return;
        // Durasi metadata kadang 0 walau pemutar sudah tahu
        // durasi aslinya; salinan ini yang ditanya ke sumber
        // lirik (objek lagu pemutar tidak diubah).
        final InnerTube.Song cur = new InnerTube.Song();
        cur.videoId = playing.videoId;
        cur.title = playing.title;
        cur.artist = playing.artist;
        cur.artistId = playing.artistId;
        cur.album = playing.album;
        cur.albumId = playing.albumId;
        cur.thumbnail = playing.thumbnail;
        cur.durationSec = playing.durationSec;
        cur.musicVideoType = playing.musicVideoType;
        if (cur.durationSec <= 0 && PlayerService.durationMs() > 0) {
            cur.durationSec = Math.round(
                    PlayerService.durationMs() / 1000f);
        }
        boolean dark = NativeData.isDark(this);
        Ui.P pal = Ui.palette(dark);
        LinearLayout panelView = SongMenu.newPanel(this, pal);
        TextView head = text("Sumber lirik", 19, true, pal.text);
        head.setGravity(Gravity.CENTER);
        head.setPadding(dp(16), dp(14), dp(16), dp(2));
        panelView.addView(head);
        TextView sub = text("Memeriksa sumber yang tersedia\u2026",
                13.5f, false, pal.muted);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(dp(16), 0, dp(16), dp(10));
        panelView.addView(sub);
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        panelView.addView(rows);
        // v1.7.8 offset sinkron per lagu ala ReChord.
        LinearLayout offRow = new LinearLayout(this);
        offRow.setOrientation(LinearLayout.HORIZONTAL);
        offRow.setGravity(Gravity.CENTER_VERTICAL);
        offRow.setPadding(dp(14), dp(10), dp(14), dp(12));
        final TextView offLabel = text("", 15, false, pal.text);
        java.util.function.IntConsumer showOff = ms ->
                offLabel.setText("Offset lirik: "
                        + (ms > 0 ? "+" : "")
                        + String.format(java.util.Locale.US,
                                "%.1f", ms / 1000f) + " dtk"
                        + (ms > 0 ? " (lirik lebih awal)"
                                : ms < 0 ? " (lirik lebih lambat)"
                                        : ""));
        showOff.accept(lyricOffsetMs);
        offRow.addView(offLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView minus = text("\u2212", 22, true, pal.text);
        minus.setContentDescription("Offset lirik kurang 0,1 detik");
        minus.setMinimumWidth(dp(48));
        minus.setMinimumHeight(dp(48));
        minus.setGravity(Gravity.CENTER);
        minus.setPadding(dp(16), dp(4), dp(16), dp(4));
        minus.setOnClickListener(v -> {
            if (!cur.videoId.equals(songVid)) return;
            lyricOffsetMs = Math.max(-5000, lyricOffsetMs - 100);
            NativeData.setLyricOffset(this, cur.videoId, lyricOffsetMs);
            showOff.accept(lyricOffsetMs);
        });
        TextView plus = text("+", 22, true, pal.text);
        plus.setContentDescription("Offset lirik tambah 0,1 detik");
        plus.setMinimumWidth(dp(48));
        plus.setMinimumHeight(dp(48));
        plus.setGravity(Gravity.CENTER);
        plus.setPadding(dp(16), dp(4), dp(16), dp(4));
        plus.setOnClickListener(v -> {
            if (!cur.videoId.equals(songVid)) return;
            lyricOffsetMs = Math.min(5000, lyricOffsetMs + 100);
            NativeData.setLyricOffset(this, cur.videoId, lyricOffsetMs);
            showOff.accept(lyricOffsetMs);
        });
        offRow.addView(minus);
        offRow.addView(plus);
        panelView.addView(offRow);
        String active = lyrics == null ? "" : lyrics.source;
        String[][] desc = {
                {"lrc.red", "Sumber komunitas \u2022 sinkronisasi presisi"},
                {"Better Lyrics", "Lirik rapi & terjemahan otomatis"},
                {"LRCLIB", "Database lirik terbuka \u2022 cocok untuk Indonesia"},
                {"LyricsPlus", "Lirik lengkap + info lagu"},
                {"UNISON", "Lirik sinkron komunitas"},
                {"Musixmatch", "Lirik sinkron Musixmatch"},
                {"Genius", "Lirik lengkap Genius"},
                {"YouTube Music", "Lirik dari YouTube Music"}};
        // state: 0 memeriksa, 1 tersedia, 2 tidak tersedia
        // (kosong beneran), 3 gagal dimuat (jaringan/server/
        // timeout -- bisa dicoba lagi, bukan "tidak ada").
        java.util.function.BiConsumer<String, Integer> addRow =
                (src, state) -> {
            boolean ok = state == 1;
            boolean isActive = src.equals(active);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            // Mepet pinggir kiri seperti contoh Denny.
            row.setPadding(dp(14), dp(11), dp(14), dp(11));
            row.setMinimumHeight(dp(48));
            row.setSelected(isActive);
            row.setContentDescription(src
                    + (isActive ? ", sumber aktif" : "")
                    + (ok ? ", tersedia"
                            : state == 0 ? ", memeriksa"
                            : state == 3 ? ", gagal dimuat"
                                    : ", tidak tersedia"));
            if (isActive) {
                GradientDrawable sel = new GradientDrawable();
                sel.setColor(dark ? 0x2E0A84FF : 0x1F0A84FF);
                sel.setCornerRadius(dp(16));
                row.setBackground(sel);
            }
            LinearLayout meta = new LinearLayout(this);
            meta.setOrientation(LinearLayout.VERTICAL);
            TextView name = text(src + (ok ? ""
                    : state == 0 ? "  \u00b7  memeriksa\u2026"
                    : state == 3
                            ? "  \u00b7  gagal dimuat, ketuk untuk coba lagi"
                            : "  \u00b7  tidak tersedia,"
                                    + " ketuk untuk coba lagi"),
                    16.5f, isActive, ok ? pal.text : pal.muted);
            meta.addView(name);
            String d = "";
            for (String[] e : desc) if (e[0].equals(src)) d = e[1];
            TextView dv = text(d, 13, false, pal.muted);
            LinearLayout.LayoutParams dvLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            dvLp.topMargin = dp(1);
            meta.addView(dv, dvLp);
            row.addView(meta, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (isActive) {
                TextView ck = text("\u2713", 19, true, 0xFF0A84FF);
                row.addView(ck);
            }
            rows.addView(row);
        };
        for (String src : LyricsEngine.SOURCES) addRow.accept(src, 0);
        handler.removeCallbacks(hideControlsRunnable);
        Dialog dialog = SongMenu.showPopup(this, insetBottom,
                panelView, true);
        if (dialog == null) { scheduleHideControls(); return; }
        dialog.setOnDismissListener(d -> scheduleHideControls());
        final String vid = cur.videoId;
        if (AudioFx.isOfflineMode(this)) {
            sub.setText("Mode offline: hanya lirik tersimpan");
            rows.removeAllViews();
            for (String src : LyricsEngine.SOURCES) {
                addRow.accept(src, src.equals(active) ? 1 : 2);
            }
            return;
        }
        LyricsEngine.fetchAllSources(this, cur, retryFailed,
                retrySource, available -> {
            if (finishing || !vid.equals(songVid)) {
                // Lagu berganti: picker lama tutup, jangan
                // macet menampilkan sumber lagu lama.
                try { dialog.dismiss(); } catch (Throwable ignored) {}
                return;
            }
            boolean anyError = false;
            for (String src : LyricsEngine.SOURCES) {
                if (!available.containsKey(src)
                        && LyricsEngine.sourceHadError(vid, src)) {
                    anyError = true;
                }
            }
            sub.setText(available.isEmpty()
                    ? anyError
                            ? "Sebagian sumber gagal dimuat, ketuk untuk coba lagi"
                            : "Tidak ada sumber lain untuk lagu ini"
                    : "Ketuk untuk ganti, lagu tetap jalan");
            rows.removeAllViews();
            for (String src : LyricsEngine.SOURCES) {
                boolean ok = available.containsKey(src);
                boolean failed = !ok
                        && LyricsEngine.sourceHadError(vid, src);
                addRow.accept(src, ok ? 1 : failed ? 3 : 2);
                if (!ok) {
                    View row = rows.getChildAt(
                            rows.getChildCount() - 1);
                    final String retrySrc = src;
                    row.setOnClickListener(v -> {
                        dialog.dismiss();
                        // Ketuk baris gagal/tidak tersedia =
                        // probe ulang eksplisit sumber itu
                        // saja (hasil kosong palsu tidak lagi
                        // terkunci TTL tanpa jalan keluar);
                        // membuka picker biasa tidak menanya
                        // ulang (hasil probe di-cache).
                        showLyricsSourcePicker(true, retrySrc);
                    });
                }
                if (ok) {
                    final LyricsEngine.Result r = available.get(src);
                    View row = rows.getChildAt(rows.getChildCount() - 1);
                    // Badge jujur sinkron vs teks saja.
                    String kind = r != null && r.hasLines()
                            ? "sinkron" : "teks saja";
                    row.setContentDescription(src + ", " + kind
                            + (src.equals(active)
                                    ? ", sumber aktif" : ""));
                    row.setOnClickListener(v -> {
                        dialog.dismiss();
                        if (!vid.equals(songVid)) return;
                        lyrics = r;
                        LyricsEngine.rememberSource(
                                PlayerActivity.this, vid, src, r);
                        lyricsLoading = false;
                        activeLine = -1; previewIdx = -2;
                        renderLyrics();
                        updatePreview(lyricClockPos()); // v1.8.0 clock+offset
                        updateLyricsProgress(
                                PlayerService.positionMs(), true);
                        updateLyricsSourceChip();
                        toast("Lirik: " + src);
                    });
                }
            }
        });
    }

    /** Three-dot bottom sheet; no Putar berikutnya/Tambah ke antrean. */
    private void showSongMenu() {
        final InnerTube.Song cur = PlayerService.currentSong();
        if (cur == null) return;
        boolean dark = NativeData.isDark(this);
        Ui.P pal = Ui.palette(dark);
        int textColor = pal.text;
        int mutedColor = pal.muted;
        int lineColor = pal.line;
        // v1.6.6: popup pemutar melayang di tengah, frosted.
        LinearLayout panelView = SongMenu.newPanel(this, pal);
        final Dialog[] dialogBox = new Dialog[1];

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(14), dp(16), dp(13));
        RoundedImageView cover = new RoundedImageView(this);
        cover.setRadius(dp(9));
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackgroundColor(0xFF2A2A2C);
        if (rawCover != null && cur.videoId.equals(coverForVid)) {
            cover.setImageBitmap(rawCover);
        } else {
            String url = thumbUrl(cur.thumbnail, 160);
            if (!url.isEmpty()) {
                final String menuVid = cur.videoId;
                ImageLoader.load(url, 160, bmp -> {
                    if (bmp != null && menuVid.equals(songVid)) {
                        cover.setImageBitmap(bmp);
                    }
                });
            }
        }
        head.addView(cover, new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout hm = new LinearLayout(this);
        hm.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams hmLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hmLp.leftMargin = dp(13);
        TextView mt = text(cur.title, 16.5f, true, textColor);
        mt.setSingleLine(true);
        mt.setEllipsize(TextUtils.TruncateAt.END);
        TextView ma = text(cur.artist == null ? "" : cur.artist,
                13.5f, false, mutedColor);
        ma.setSingleLine(true);
        ma.setEllipsize(TextUtils.TruncateAt.END);
        hm.addView(mt);
        hm.addView(ma);
        head.addView(hm, hmLp);
        panelView.addView(head);
        panelView.addView(divider(lineColor));

        panelView.addView(menuItem(IconView.PLAYLIST_ADD, "Tambah ke playlist",
                textColor, () -> {
                    if (dialogBox[0] != null) dialogBox[0].dismiss();
                    // Langsung dari pemutar (seperti artis/album):
                    // sheet playlist yang sama dengan popup lagu
                    // lain, pemutar tetap terbuka.
                    SongMenu.showPlaylists(playerHost(), cur, true);
                }));
        panelView.addView(divider(lineColor));
        panelView.addView(menuItem(IconView.RADIO, "Mulai radio dari lagu ini",
                textColor, () -> {
                    if (dialogBox[0] != null) dialogBox[0].dismiss();
                    SongMenu.startRadio(playerHost(), cur);
                }));
        panelView.addView(divider(lineColor));
        panelView.addView(menuItem(IconView.SHARE, "Bagikan", textColor, () -> {
            if (dialogBox[0] != null) dialogBox[0].dismiss();
            String text = shareText(cur);
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, text);
            try {
                startActivity(Intent.createChooser(send, "Bagikan"));
            } catch (Exception e) {
                toast("Bagikan tidak tersedia");
            }
        }));
        if ((cur.artist != null && !cur.artist.isEmpty())
                || (cur.artistId != null && !cur.artistId.isEmpty())) {
            panelView.addView(divider(lineColor));
            panelView.addView(menuItem(IconView.ARTIST, "Lihat Artis",
                    textColor, () -> openArtistAlbum(true, cur,
                            dialogBox[0])));
        }
        panelView.addView(divider(lineColor));
        panelView.addView(menuItem(IconView.ALBUM, "Lihat Album",
                textColor, () -> openArtistAlbum(false, cur,
                        dialogBox[0])));
        // v1.7.5 (Denny): unduh offline + timer tidur.
        panelView.addView(divider(lineColor));
        boolean downloaded = Downloads.isDownloaded(this, cur.videoId);
        panelView.addView(menuItem(IconView.DOWNLOAD,
                downloaded ? "Hapus unduhan"
                        : Downloads.isDownloading(cur.videoId)
                                ? "Sedang diunduh…"
                                : "Unduh untuk offline",
                textColor, () -> {
                    if (dialogBox[0] != null) dialogBox[0].dismiss();
                    if (Downloads.isDownloading(cur.videoId)) {
                        toast("Sedang diunduh…");
                    } else if (Downloads.isDownloaded(this, cur.videoId)) {
                        new android.app.AlertDialog.Builder(this)
                                .setTitle("Hapus unduhan?")
                                .setMessage(cur.title)
                                .setNegativeButton("Batal", null)
                                .setPositiveButton("Hapus", (d, w) -> {
                                    Downloads.delete(this,
                                            cur.videoId);
                                    toast("Unduhan dihapus");
                                }).show();
                    } else {
                        toast("Mengunduh " + cur.title + "…");
                        Downloads.download(this, cur,
                                (ok, msg) -> toast(msg));
                    }
                }));
        panelView.addView(divider(lineColor));
        long remainMs = PlayerService.sleepTimerEndMs
                - System.currentTimeMillis();
        panelView.addView(menuItem(IconView.MOON,
                remainMs > 0
                        ? "Timer tidur • "
                                + Math.max(1, (remainMs + 59999) / 60000)
                                + " menit lagi"
                        : "Timer tidur",
                textColor, () -> {
                    if (dialogBox[0] != null) dialogBox[0].dismiss();
                    showSleepTimer();
                }));

        dialogBox[0] = SongMenu.showPopup(this, insetBottom,
                panelView, true);
        holdControlsForDialog(dialogBox[0]);
    }

    private View divider(int color) {
        View v = new View(this);
        v.setBackgroundColor(color);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        return v;
    }

    private View menuItem(int iconType, String label, int textColor,
                          Runnable action) {
        return menuItem(iconType, label, textColor, false, action);
    }

    private View menuItem(int iconType, String label, int textColor,
                          boolean checked, Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(14), dp(16), dp(14));
        IconView icon = new IconView(this, iconType);
        icon.setStrokeWidthUnits(1.8f);
        // v1.6.6: ikon standar berwarna, jangan 3D.
        icon.setIconColor(iconType == IconView.PLAYLIST_ADD ? 0xFF30D158
                : iconType == IconView.RADIO ? 0xFFFF453A
                : iconType == IconView.SHARE ? 0xFF64D2FF
                : iconType == IconView.ARTIST ? 0xFFFF375F
                : iconType == IconView.ALBUM ? 0xFFFF6482
                : iconType == IconView.DOWNLOAD ? 0xFF0A84FF
                : iconType == IconView.MOON ? 0xFF5E5CE6
                : Ui.ACCENT);
        row.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView tv = text(label, 16.5f, false, textColor);
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tvLp.leftMargin = dp(14);
        row.addView(tv, tvLp);
        if (checked) {
            row.addView(text("\u2713", 19, true, textColor));
            row.setContentDescription(label + ", terpilih");
        } else {
            row.setContentDescription(label);
        }
        row.setMinimumHeight(dp(48));
        row.setOnClickListener(v -> action.run());
        return row;
    }

    /** v1.7.5 (Denny): timer tidur di popup pemutar. */
    private void showSleepTimer() {
        boolean dark = NativeData.isDark(this);
        Ui.P pal = Ui.palette(dark);
        LinearLayout panelView = SongMenu.newPanel(this, pal);
        TextView head = text("Timer tidur", 20, true, pal.text);
        head.setPadding(dp(16), dp(14), dp(16), dp(10));
        panelView.addView(head);
        final Dialog[] dialogBox = new Dialog[1];
        long remain = PlayerService.sleepTimerEndMs
                - System.currentTimeMillis();
        int activeMin = remain <= 0 ? 0
                : (int) Math.max(1, (remain + 59999) / 60000);
        int[] options = {0, 5, 15, 30, 45, 60};
        for (int i = 0; i < options.length; i++) {
            final int minutes = options[i];
            if (i > 0) panelView.addView(divider(pal.line));
            boolean checked = minutes == 0 ? remain <= 0
                    : Math.abs(activeMin - minutes) <= 1;
            String label = minutes == 0 ? "Mati"
                    : minutes + " menit"
                            + (checked ? " • " + activeMin
                                    + " menit lagi" : "");
            panelView.addView(menuItem(IconView.MOON, label,
                    pal.text, checked, () -> {
                        if (dialogBox[0] != null) {
                            dialogBox[0].dismiss();
                        }
                        if (minutes == 0 && remain <= 0) {
                            toast("Timer tidur sudah mati");
                            return;
                        }
                        try {
                            startService(new Intent(this,
                                    PlayerService.class)
                                    .setAction(PlayerService
                                            .ACTION_SLEEP_TIMER)
                                    .putExtra("minutes", minutes));
                        } catch (Throwable t) {
                            toast("Timer tidur gagal diatur");
                            return;
                        }
                        toast(minutes == 0
                                ? "Timer tidur mati"
                                : "Musik berhenti dalam "
                                        + minutes + " menit");
                    }));
        }
        dialogBox[0] = SongMenu.showPopup(this, insetBottom,
                panelView, true);
        holdControlsForDialog(dialogBox[0]);
    }

    /**
     * v1.7.5 (Denny): popup Audio output -- Cast dihilangkan,
     * output yang ada otomatis muncul di daftar (speaker HP,
     * Bluetooth, kabel) tinggal pilih; volume nyata; Audio
     * Pipeline aktif dengan info nyata lagu yang jalan.
     */
    private void showAudioOutput() {
        boolean dark = NativeData.isDark(this);
        Ui.P pal = Ui.palette(dark);
        LinearLayout panelView = SongMenu.newPanel(this, pal);
        TextView head = text("Audio output", 20, true, pal.text);
        head.setPadding(dp(16), dp(14), dp(16), dp(10));
        panelView.addView(head);

        final Dialog[] dialogBox = new Dialog[1];
        // Baris Otomatis: jalan kembali dari output persisten
        // (sapuan3 B6 tambahan).
        boolean autoOutput = getSharedPreferences(
                SettingsActivity.PREFS, MODE_PRIVATE)
                .getString("outputDeviceKey", null) == null;
        panelView.addView(audioRow(pal, IconView.PHONE,
                "Otomatis", "Ikuti perangkat yang terhubung",
                autoOutput, true, () -> {
                    boolean ok = PlayerService.instance != null
                            && PlayerService.instance
                                    .setPreferredOutput(null);
                    toast(ok ? "Output: Otomatis"
                            : "Output gagal diganti");
                    lastRoutedCheckAt = 0;
                    if (dialogBox[0] != null) dialogBox[0].dismiss();
                }));
        int routedId = PlayerService.instance == null ? -1
                : PlayerService.instance.routedDeviceId();
        java.util.List<android.media.AudioDeviceInfo> outputs =
                PlayerService.instance == null
                        ? new ArrayList<>()
                        : PlayerService.instance.availableOutputs();
        if (outputs.isEmpty()) {
            panelView.addView(audioRow(pal, IconView.PHONE,
                    "Denny's Phone", "Playing here", true, true,
                    () -> toast("Memutar di HP ini")));
        }
        for (final android.media.AudioDeviceInfo dev : outputs) {
            boolean active = dev.getId() == routedId
                    || (routedId < 0 && dev.getType()
                            == android.media.AudioDeviceInfo
                                    .TYPE_BUILTIN_SPEAKER);
            panelView.addView(audioRow(pal,
                    outputIcon(dev.getType()),
                    outputName(dev),
                    active ? "Playing here" : outputKind(dev.getType()),
                    active, true, () -> {
                        boolean ok = PlayerService.instance != null
                                && PlayerService.instance
                                        .setPreferredOutput(dev);
                        toast(ok ? "Output: " + outputName(dev)
                                : "Output gagal diganti");
                        if (ok && deviceView != null) {
                            deviceView.setText(outputName(dev));
                        }
                        if (dialogBox[0] != null) {
                            dialogBox[0].dismiss();
                        }
                    }));
        }

        LinearLayout volCard = audioCard(pal);
        LinearLayout volRow = new LinearLayout(this);
        volRow.setOrientation(LinearLayout.HORIZONTAL);
        volRow.setGravity(Gravity.CENTER_VERTICAL);
        volRow.setPadding(dp(16), dp(12), dp(16), dp(12));
        IconView spk = new IconView(this, IconView.SPEAKER_HI);
        spk.setIconColor(pal.text);
        volRow.addView(spk, new LinearLayout.LayoutParams(dp(20), dp(20)));
        ScrubberView vol = new ScrubberView(this, 4, 0.28f, 0.92f);
        vol.setColors(dyn1, dyn2);
        vol.setThumbVisible(false);
        int max = audioManager == null ? 0
                : audioManager.getStreamMaxVolume(
                        AudioManager.STREAM_MUSIC);
        int curVol = audioManager == null ? 0
                : audioManager.getStreamVolume(
                        AudioManager.STREAM_MUSIC);
        vol.setProgress(max > 0 ? (float) curVol / max : 0f);
        vol.setContentDescription("Volume "
                + (max > 0 ? Math.round(100f * curVol / max) : 0)
                + "%");
        vol.setListener(new ScrubberView.Listener() {
            @Override public void onScrub(float pf) {
                if (audioManager == null) return;
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC,
                        Math.round(pf * max), 0);
                vol.setContentDescription("Volume "
                        + Math.round(pf * 100) + "%");
            }
            @Override public void onRelease(float pf) {}
        });
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
                0, dp(28), 1f);
        vLp.leftMargin = dp(14);
        volRow.addView(vol, vLp);
        volCard.addView(volRow);
        panelView.addView(volCard);

        panelView.addView(audioRow(pal, IconView.WAVE_EQ,
                "Audio Pipeline", pipelineSummary(),
                false, true, () -> {
                    if (dialogBox[0] != null) dialogBox[0].dismiss();
                    showAudioPipeline();
                }));
        dialogBox[0] = SongMenu.showPopup(this, insetBottom,
                panelView, false);
        holdControlsForDialog(dialogBox[0]);
    }

    private int outputIcon(int type) {
        if (type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || type == android.media.AudioDeviceInfo
                        .TYPE_BLUETOOTH_SCO
                || type == android.media.AudioDeviceInfo
                        .TYPE_BLE_HEADSET
                || type == android.media.AudioDeviceInfo
                        .TYPE_BLE_SPEAKER) {
            return IconView.RADIO;
        }
        if (type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET
                || type == android.media.AudioDeviceInfo
                        .TYPE_WIRED_HEADPHONES
                || type == android.media.AudioDeviceInfo
                        .TYPE_USB_HEADSET
                || type == android.media.AudioDeviceInfo
                        .TYPE_USB_DEVICE) {
            return IconView.SPEAKER_HI;
        }
        return IconView.PHONE;
    }

    private String outputName(android.media.AudioDeviceInfo dev) {
        int type = dev.getType();
        return PlayerService.outputLabel(dev);
    }

    private String outputKind(int type) {
        switch (type) {
            case android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER:
                return "Speaker HP";
            case android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE:
                return "Earpiece";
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

    /** Ringkasan pipeline nyata buat subjudul barisnya. */
    private String pipelineSummary() {
        try {
            InnerTube.Stream st = PlayerService.instance == null
                    ? null
                    : PlayerService.instance.currentStreamInfo();
            java.io.File local = PlayerService.instance == null
                    ? null
                    : PlayerService.instance.currentLocalFileInfo();
            StringBuilder b = new StringBuilder();
            if (local != null) {
                b.append(local.getAbsolutePath().contains("downloads")
                        ? "Unduhan offline" : "File lokal");
            } else if (st != null && st.isHls) {
                b.append("HLS");
            } else {
                b.append("Streaming");
            }
            if (st != null && st.mime != null && !st.mime.isEmpty()) {
                b.append(" • ").append(shortMime(st.mime));
            }
            String routed = PlayerService.instance == null ? ""
                    : PlayerService.instance.routedDeviceName();
            if (!routed.isEmpty()) b.append(" • ").append(routed);
            return b.toString();
        } catch (Throwable t) {
            return "Info lagu yang sedang jalan";
        }
    }

    private String shortMime(String mime) {
        String m = mime.split(";")[0].trim();
        if (m.contains("mp4")) return "AAC";
        if (m.contains("webm") || m.contains("opus")) return "Opus";
        if (m.contains("mpegURL")) return "HLS";
        return m;
    }

    /**
     * Detail Audio Pipeline seperti mock disetujui Denny
     * (wavebeat-audio-pipeline-frosted.gif): popup frosted
     * transparan seperti popup WaveBeat lain, judul +
     * subjudul tengah tetap diam, isi scroll jalur menurun
     * garis + ikon lingkaran kiri TRACK INFO -> DECODER ->
     * RESAMPLER -> DSP -> OUTPUT DEVICE, SATU titik putih
     * mengalir turun mengikuti garis berulang (halo putih
     * lembut, ekor tipis, memudar di ujung dan saat lewati
     * ikon; Kurangi animasi = titik diam), tombol Done
     * merah bawah tetap diam. Nilai = data asli lagu yang
     * sedang main; yang tidak diekspos API Android ditandai
     * jujur (—, catatan decoder, MediaPlayer apa adanya,
     * bukan AudioTrack langsung seperti contoh mock).
     * Playback tidak disentuh: hanya getter read-only
     * PlayerService + probe container di background.
     */
    private void showAudioPipeline() {
        boolean dark = NativeData.isDark(this);
        Ui.P pal = Ui.palette(dark);
        InnerTube.Stream st = PlayerService.instance == null ? null
                : PlayerService.instance.currentStreamInfo();
        java.io.File local = PlayerService.instance == null ? null
                : PlayerService.instance.currentLocalFileInfo();
        InnerTube.Song cur = PlayerService.currentSong();
        android.media.AudioDeviceInfo routedDev =
                PlayerService.instance == null ? null
                        : PlayerService.instance.routedDeviceInfo();
        String routedName = PlayerService.instance == null
                ? "Denny's Phone"
                : PlayerService.instance.routedDeviceName();
        int outRate = pipelineOutputRate(routedDev);
        boolean master = AudioFx.eqEnabled(this);
        String off = Lang.t(this, "Mati");

        // ---- nilai sinkron yang sudah pasti asli ----
        String source;
        if (local != null) {
            source = Lang.t(this,
                    local.getAbsolutePath().contains("downloads")
                            ? "Unduhan offline" : "Cache lokal");
        } else if (st != null) {
            source = st.isHls ? "YouTube Music (HLS)"
                    : "YouTube Music";
        } else {
            source = "—";
        }
        String format = st != null && st.mime != null
                && !st.mime.isEmpty()
                ? shortMime(st.mime) : "Memuat…";
        long bytes = local != null ? local.length()
                : st != null ? st.contentLength : -1;
        String bitrate = "Memuat…";
        if (bytes > 0 && cur != null && cur.durationSec > 0) {
            bitrate = "±" + Math.round(
                    bytes * 8.0 / cur.durationSec / 1000)
                    + " kbps";
        }
        String eqPreset = !master ? off
                : AudioFx.eq9PresetLabel(this)
                        + (AudioFx.isAttached()
                                ? "" : " (not attached)");
        int cfSec = AudioFx.crossfadeSec(this);
        String crossfade = cfSec <= 0 ? off
                : cfSec + " " + Lang.t(this, "detik");
        String stereo = master
                && AudioFx.fxBool(this, "fxStereoOn", true)
                ? AudioFx.fxInt(this, "fxStereoWidth", 50) + "%"
                : off;
        String outRateText = outRate > 0
                ? pipelineKhz(outRate) : "—";

        // ---- panel frosted: header tetap, isi scroll,
        // Done tetap (SongMenu.showPopup meng-scroll
        // semuanya, jadi dialog ini meniru persis gaya
        // frosted/dim/blur-nya dengan struktur tetap) ----
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(SongMenu.frostedBg(this, dark));
        panel.setElevation(dp(18));
        panel.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(),
                        view.getHeight(), dp(26));
            }
        });
        panel.setClipToOutline(true);
        panel.setOnClickListener(v -> { /* telan klik panel */ });

        TextView head = text("Audio Pipeline", 21, true, pal.text);
        head.setGravity(Gravity.CENTER);
        head.setPadding(dp(22), dp(18), dp(22), 0);
        panel.addView(head);
        TextView sub = text(
                "Live signal path, decoder to output",
                13.5f, false, pal.muted);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(dp(22), dp(5), dp(22), 0);
        panel.addView(sub);
        panel.addView(pipelineDivider(pal, 22, 14, 0));

        FrameLayout content = new FrameLayout(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(66), dp(4), dp(24), dp(18));
        List<View> headers = new ArrayList<>();
        PipelineRailView rail = new PipelineRailView(pal, headers,
                Ui.reduceAnimations(this));
        content.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(rail, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        addPipelineSection(col, pal, headers, "TRACK INFO", true);
        addPipelineLine(col, pal, "Source", source, false);
        final TextView formatRow = addPipelineLine(col, pal,
                "Format", format, false);
        // Sumber lossy AAC/Opus tidak punya bit depth PCM.
        addPipelineLine(col, pal, "Bit Depth", "—", false);
        final TextView sampleRow = addPipelineLine(col, pal,
                "Sample Rate", "Memuat…", false);
        final TextView bitrateRow = addPipelineLine(col, pal,
                "Bitrate", bitrate, false);
        final TextView channelsRow = addPipelineLine(col, pal,
                "Channels", "Memuat…", false);

        addPipelineSection(col, pal, headers, "DECODER", false);
        final TextView decoderRow = addPipelineLine(col, pal,
                "Decoder Name", "Memuat…", true);
        TextView decNote = text(
                "(pendukung format ini; decoder aktif "
                        + "MediaPlayer tidak diekspos Android)",
                12.5f, false, pal.muted);
        decNote.setPadding(0, 0, 0, dp(4));
        col.addView(decNote);
        addPipelineLine(col, pal, "Format", "PCM", false);

        addPipelineSection(col, pal, headers, "RESAMPLER", false);
        final TextView ioRow = addPipelineLine(col, pal, "I/O Rate",
                "Memuat… → " + outRateText, false);
        addPipelineLine(col, pal, "Type", "Android", false);
        addPipelineLine(col, pal, "Cutoff", "—", false);

        addPipelineSection(col, pal, headers, "DSP", false);
        addPipelineLine(col, pal, "PCM Format",
                "Float32 (mixer Android)", false);
        addPipelineLine(col, pal, "Sample Rate",
                outRateText, false);
        addPipelineLine(col, pal, "EQ Preset", eqPreset, false);
        addPipelineLine(col, pal, "Crossfade", crossfade, false);
        addPipelineLine(col, pal, "Stereo Expand", stereo, false);
        addPipelineLine(col, pal, "Output API",
                "MediaPlayer", false);
        final TextView bitExactRow = addPipelineLine(col, pal,
                "Bit-exact",
                pipelineBitExact(0, outRate, master), false);

        addPipelineSection(col, pal, headers,
                "OUTPUT DEVICE", false);
        addPipelineLine(col, pal, "Device Name",
                routedName, true);
        addPipelineLine(col, pal, "Route",
                pipelineRoute(routedDev), false);
        addPipelineLine(col, pal, "Transport",
                "MediaPlayer", false);
        addPipelineLine(col, pal, "Direct",
                "Not Supported (Mixed Path)", true);
        addPipelineLine(col, pal, "Output Format",
                "PCM / " + outRateText, false);

        int screenH = getResources().getDisplayMetrics()
                .heightPixels;
        int screenW = getResources().getDisplayMetrics()
                .widthPixels;
        SongMenu.MaxScroll scroll = new SongMenu.MaxScroll(this,
                Math.max(dp(240),
                        (int) (screenH * 0.82f) - dp(132)));
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(pipelineDivider(pal, 22, 0, 0));

        TextView done = text("Done", 17, true,
                dark ? 0xFFFF453A : 0xFFFF3B30);
        done.setGravity(Gravity.CENTER);
        done.setPadding(0, dp(15), 0, dp(16));
        done.setContentDescription(Lang.t(this, "Selesai"));
        Ui.ripple(done, 26, dark);
        panel.addView(done);

        Dialog dialog = new Dialog(this,
                android.R.style.Theme_Translucent_NoTitleBar);
        FrameLayout wrap = new FrameLayout(this);
        int sideMargin = dp(22);
        int maxW = dp(560);
        if (screenW - sideMargin * 2 > maxW) {
            sideMargin = (screenW - maxW) / 2;
        }
        FrameLayout.LayoutParams panelLp =
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        panelLp.gravity = Gravity.CENTER;
        panelLp.leftMargin = sideMargin;
        panelLp.rightMargin = sideMargin;
        wrap.addView(panel, panelLp);
        wrap.setContentDescription(Lang.t(this, "Tutup"));
        wrap.setOnClickListener(v -> dialog.dismiss());
        done.setOnClickListener(v -> dialog.dismiss());
        dialog.setContentView(wrap, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(
                    new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            w.setDimAmount(0.34f);
            w.addFlags(WindowManager.LayoutParams
                    .FLAG_DIM_BEHIND);
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                w.addFlags(WindowManager.LayoutParams
                        .FLAG_BLUR_BEHIND);
                w.getAttributes().setBlurBehindRadius(dp(28));
            }
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
            Ui.applySystemBars(w, dark);
            w.setSoftInputMode(WindowManager.LayoutParams
                    .SOFT_INPUT_ADJUST_RESIZE);
            w.addFlags(WindowManager.LayoutParams
                    .FLAG_LAYOUT_NO_LIMITS);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
            }
        }
        dialog.show();
        panel.setAlpha(0f);
        panel.setScaleX(0.92f);
        panel.setScaleY(0.92f);
        panel.setTranslationY(dp(14));
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .translationY(0)
                .setDuration(Ui.animMs(this, 300))
                .setInterpolator(new PathInterpolator(
                        0.32f, 0.72f, 0.24f, 1f)).start();
        holdControlsForDialog(dialog);

        // ---- probe container + decoder di background ----
        // Extractor membaca header container lagu yang
        // sedang main (file lokal, atau URL stream
        // progressive dengan User-Agent stream itu sendiri;
        // HLS dilewati). Gagal = nilai jujur —, bukan
        // tebakan dari itag/mock. Cookie auth tidak
        // direplikasi di sini; URL yang butuh cookie bisa
        // gagal probe dan tampil —.
        final String mime0 = st != null && st.mime != null
                ? st.mime.split(";")[0].trim() : "audio/mp4";
        final String streamUrl = local == null && st != null
                && !st.isHls ? st.url : null;
        final String streamUa = st != null ? st.userAgent : null;
        final String bitrateFallback = bitrate;
        Ui.io(() -> {
            int inRate = 0;
            int channels = 0;
            long probeBitrate = 0;
            String probeMime = null;
            try {
                android.media.MediaExtractor ex =
                        new android.media.MediaExtractor();
                try {
                    boolean haveSource = false;
                    if (local != null) {
                        ex.setDataSource(
                                local.getAbsolutePath());
                        haveSource = true;
                    } else if (streamUrl != null
                            && !streamUrl.isEmpty()) {
                        Map<String, String> h =
                                new LinkedHashMap<>();
                        if (streamUa != null
                                && !streamUa.isEmpty()) {
                            h.put("User-Agent", streamUa);
                        }
                        ex.setDataSource(streamUrl, h);
                        haveSource = true;
                    }
                    if (haveSource) {
                        for (int i = 0;
                                i < ex.getTrackCount(); i++) {
                            android.media.MediaFormat f =
                                    ex.getTrackFormat(i);
                            String m = f.getString(android.media
                                    .MediaFormat.KEY_MIME);
                            if (m == null || !m.startsWith(
                                    "audio/")) continue;
                            probeMime = m;
                            try {
                                inRate = f.getInteger(android
                                        .media.MediaFormat
                                        .KEY_SAMPLE_RATE);
                            } catch (Throwable ignored) {}
                            try {
                                channels = f.getInteger(android
                                        .media.MediaFormat
                                        .KEY_CHANNEL_COUNT);
                            } catch (Throwable ignored) {}
                            try {
                                probeBitrate = f.getInteger(
                                        android.media.MediaFormat
                                                .KEY_BIT_RATE);
                            } catch (Throwable ignored) {}
                            break;
                        }
                    }
                } finally {
                    ex.release();
                }
            } catch (Throwable ignored) {}
            if ((inRate <= 0 || probeBitrate <= 0)
                    && local != null) {
                try {
                    android.media.MediaMetadataRetriever r =
                            new android.media
                                    .MediaMetadataRetriever();
                    try {
                        r.setDataSource(local.getAbsolutePath());
                        if (inRate <= 0) {
                            String sr = r.extractMetadata(android
                                    .media.MediaMetadataRetriever
                                    .METADATA_KEY_SAMPLERATE);
                            if (sr != null) {
                                inRate = Integer.parseInt(sr);
                            }
                        }
                        if (probeBitrate <= 0) {
                            String br = r.extractMetadata(android
                                    .media.MediaMetadataRetriever
                                    .METADATA_KEY_BITRATE);
                            if (br != null) {
                                probeBitrate =
                                        Long.parseLong(br);
                            }
                        }
                    } finally {
                        r.release();
                    }
                } catch (Throwable ignored) {}
            }
            String decoder = "—";
            try {
                String mime = probeMime != null ? probeMime
                        : mime0.contains("mpegURL")
                                ? "audio/mp4" : mime0;
                android.media.MediaCodecList list =
                        new android.media.MediaCodecList(
                                android.media.MediaCodecList
                                        .REGULAR_CODECS);
                outer:
                for (android.media.MediaCodecInfo info
                        : list.getCodecInfos()) {
                    if (info.isEncoder()) continue;
                    for (String t : info.getSupportedTypes()) {
                        if (t.equalsIgnoreCase(mime)) {
                            decoder = info.getName();
                            break outer;
                        }
                    }
                }
            } catch (Throwable ignored) {}
            final int fInRate = inRate;
            final int fChannels = channels;
            final long fBitrate = probeBitrate;
            final String fMime = probeMime;
            final String fDecoder = decoder;
            Ui.main(() -> {
                if (finishing || !dialog.isShowing()) return;
                if (fMime != null) {
                    setPipelineLine(formatRow, pal, "Format",
                            shortMime(fMime), false);
                } else if (format.startsWith("Memuat")) {
                    setPipelineLine(formatRow, pal, "Format",
                            "—", false);
                }
                setPipelineLine(sampleRow, pal, "Sample Rate",
                        fInRate > 0 ? pipelineKhz(fInRate)
                                : "—", false);
                setPipelineLine(bitrateRow, pal, "Bitrate",
                        fBitrate > 0
                                ? Math.round(fBitrate / 1000.0)
                                        + " kbps"
                                : bitrateFallback.startsWith(
                                                "Memuat")
                                        ? "—" : bitrateFallback,
                        false);
                setPipelineLine(channelsRow, pal, "Channels",
                        fChannels == 1 ? "Mono"
                                : fChannels == 2 ? "Stereo"
                                : fChannels > 2
                                        ? fChannels + " ch"
                                        : "—", false);
                setPipelineLine(decoderRow, pal, "Decoder Name",
                        fDecoder, true);
                setPipelineLine(ioRow, pal, "I/O Rate",
                        (fInRate > 0 ? pipelineKhz(fInRate)
                                : "—") + " → " + outRateText,
                        false);
                setPipelineLine(bitExactRow, pal, "Bit-exact",
                        pipelineBitExact(fInRate, outRate,
                                master), false);
                rail.invalidate();
            });
        });
    }

    /** Sample rate output device asli (properti sistem,
     *  cadangan daftar rate device ter-route). */
    private int pipelineOutputRate(
            android.media.AudioDeviceInfo routedDev) {
        try {
            String sr = audioManager == null ? null
                    : audioManager.getProperty(AudioManager
                            .PROPERTY_OUTPUT_SAMPLE_RATE);
            if (sr != null) {
                int v = Integer.parseInt(sr);
                if (v > 0) return v;
            }
        } catch (Throwable ignored) {}
        try {
            if (routedDev != null) {
                for (int v : routedDev.getSampleRates()) {
                    if (v > 0) return v;
                }
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    private String pipelineKhz(int hz) {
        float khz = hz / 1000f;
        if (khz == Math.round(khz)) {
            return Math.round(khz) + " kHz";
        }
        String s = String.format(java.util.Locale.US,
                "%.2f", khz);
        while (s.endsWith("0")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s + " kHz";
    }

    private String pipelineRoute(
            android.media.AudioDeviceInfo dev) {
        if (dev == null) return "PHONE";
        switch (dev.getType()) {
            case android.media.AudioDeviceInfo
                    .TYPE_BUILTIN_SPEAKER:
            case android.media.AudioDeviceInfo
                    .TYPE_BUILTIN_EARPIECE:
                return "PHONE";
            case android.media.AudioDeviceInfo
                    .TYPE_BLUETOOTH_A2DP:
            case android.media.AudioDeviceInfo
                    .TYPE_BLUETOOTH_SCO:
            case android.media.AudioDeviceInfo
                    .TYPE_BLE_HEADSET:
            case android.media.AudioDeviceInfo
                    .TYPE_BLE_SPEAKER:
                return "BLUETOOTH";
            case android.media.AudioDeviceInfo
                    .TYPE_WIRED_HEADSET:
            case android.media.AudioDeviceInfo
                    .TYPE_WIRED_HEADPHONES:
                return "WIRED";
            case android.media.AudioDeviceInfo
                    .TYPE_USB_HEADSET:
            case android.media.AudioDeviceInfo
                    .TYPE_USB_DEVICE:
                return "USB";
            case android.media.AudioDeviceInfo.TYPE_HDMI:
                return "HDMI";
            default:
                return "OUTPUT";
        }
    }

    /** Bit-exact jujur: resample/DSP/mixed path semuanya
     *  mengubah PCM, jadi tidak pernah diklaim exact. */
    private String pipelineBitExact(int inRate, int outRate,
                                    boolean master) {
        if (inRate > 0 && outRate > 0 && inRate != outRate) {
            return "No (resampled)";
        }
        if (master) return "No (DSP aktif)";
        return "No (mixed path)";
    }

    private View pipelineDivider(Ui.P pal, int sideDp,
                                 int topDp, int bottomDp) {
        View v = new View(this);
        v.setBackgroundColor(pal.line);
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        Math.max(1, dp(1)));
        lp.leftMargin = dp(sideDp);
        lp.rightMargin = dp(sideDp);
        lp.topMargin = dp(topDp);
        lp.bottomMargin = dp(bottomDp);
        v.setLayoutParams(lp);
        return v;
    }

    private void addPipelineSection(LinearLayout col, Ui.P pal,
                                    List<View> headers,
                                    String title, boolean first) {
        if (!first) {
            View div = new View(this);
            div.setBackgroundColor(pal.line);
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            Math.max(1, dp(1)));
            lp.topMargin = dp(14);
            lp.bottomMargin = dp(16);
            col.addView(div, lp);
        }
        TextView h = text(title, 13, true, pal.muted);
        h.setLetterSpacing(0.05f);
        h.setPadding(0, first ? dp(8) : 0, 0, dp(8));
        col.addView(h);
        headers.add(h);
    }

    private TextView addPipelineLine(LinearLayout col, Ui.P pal,
                                     String label, String value,
                                     boolean stacked) {
        TextView tv = new TextView(this);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tv.setTypeface(Ui.font(this, 400));
        tv.setIncludeFontPadding(false);
        tv.setLineSpacing(dp(3), 1f);
        tv.setPadding(0, dp(4), 0, dp(4));
        setPipelineLine(tv, pal, label, value, stacked);
        col.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return tv;
    }

    /** Label tebal + nilai reguler seperti mock; nilai
     *  panjang (nama decoder/device, Direct) di baris
     *  berikutnya persis mock. */
    private void setPipelineLine(TextView tv, Ui.P pal,
                                 String label, String value,
                                 boolean stacked) {
        SpannableStringBuilder b = new SpannableStringBuilder();
        b.append(label).append(stacked ? ":\n" : ": ");
        int labelEnd = b.length();
        b.append(value == null || value.isEmpty()
                ? "—" : value);
        b.setSpan(new StyleSpan(Typeface.BOLD), 0, labelEnd,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new ForegroundColorSpan(pal.text), 0,
                labelEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new ForegroundColorSpan(
                pal.dark ? 0xFFD9D9DE : 0xFF3A3A3C),
                labelEnd, b.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        tv.setText(b);
    }

    /**
     * Rel kiri Audio Pipeline: garis menurun, ikon
     * lingkaran tiap section, dan SATU titik putih
     * mengalir turun berulang dengan halo putih lembut +
     * ekor tipis; memudar di kedua ujung dan saat lewati
     * ikon (titik digambar di bawah lingkaran ikon).
     * Kurangi animasi: titik diam di bawah ikon pertama,
     * tanpa animator. Animator berhenti saat popup
     * ditutup (detach) / jendela tak terlihat.
     */
    private class PipelineRailView extends View {
        private final Ui.P pal;
        private final List<View> headers;
        private final boolean reduce;
        private final Paint linePaint =
                new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint =
                new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint circlePaint =
                new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyphStroke =
                new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyphFill =
                new Paint(Paint.ANTI_ALIAS_FLAG);
        private ValueAnimator flow;
        private float phase = 0f;

        PipelineRailView(Ui.P pal, List<View> headers,
                         boolean reduce) {
            super(PlayerActivity.this);
            this.pal = pal;
            this.headers = headers;
            this.reduce = reduce;
            setImportantForAccessibility(
                    IMPORTANT_FOR_ACCESSIBILITY_NO);
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeCap(Paint.Cap.ROUND);
            glyphStroke.setStyle(Paint.Style.STROKE);
            glyphStroke.setStrokeCap(Paint.Cap.ROUND);
            glyphStroke.setStrokeJoin(Paint.Join.ROUND);
            glyphFill.setStyle(Paint.Style.FILL);
            dotPaint.setStyle(Paint.Style.FILL);
        }

        private void startFlow() {
            if (reduce || flow != null) return;
            flow = ValueAnimator.ofFloat(0f, 1f);
            flow.setDuration(6000);
            flow.setRepeatCount(ValueAnimator.INFINITE);
            flow.setRepeatMode(ValueAnimator.RESTART);
            flow.setInterpolator(new LinearInterpolator());
            flow.addUpdateListener(a -> {
                phase = (float) a.getAnimatedValue();
                invalidate();
            });
            flow.start();
        }

        private void stopFlow() {
            if (flow != null) {
                flow.cancel();
                flow = null;
            }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            startFlow();
        }

        @Override
        protected void onDetachedFromWindow() {
            stopFlow();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (visibility == VISIBLE) startFlow();
            else stopFlow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (headers.isEmpty()) return;
            float x = dp(38);
            float[] centers = new float[headers.size()];
            for (int i = 0; i < headers.size(); i++) {
                View v = headers.get(i);
                float y = v.getHeight() / 2f;
                while (v != null && v != getParent()) {
                    y += v.getTop();
                    v = v.getParent() instanceof View
                            ? (View) v.getParent() : null;
                }
                centers[i] = y;
            }
            float firstY = centers[0];
            float lastY = centers[centers.length - 1];
            linePaint.setColor(pal.dark
                    ? 0x33FFFFFF : 0x26000000);
            linePaint.setStrokeWidth(dp(1.5f));
            canvas.drawLine(x, firstY, x, lastY, linePaint);

            // Satu titik putih mengalir turun.
            float dotY;
            float alpha;
            if (reduce) {
                dotY = Math.min(lastY, firstY + dp(40));
                alpha = 1f;
            } else {
                dotY = firstY + (lastY - firstY) * phase;
                alpha = Math.min(1f,
                        Math.min(phase, 1f - phase) / 0.06f);
                alpha = Math.max(0f, alpha);
                for (float cy : centers) {
                    float d = Math.abs(dotY - cy);
                    if (d < dp(20)) {
                        alpha *= 0.25f + 0.75f * (d / dp(20));
                    }
                }
            }
            if (alpha > 0.01f) {
                float tail = dp(36);
                Paint tailPaint = new Paint(
                        Paint.ANTI_ALIAS_FLAG);
                tailPaint.setStyle(Paint.Style.STROKE);
                tailPaint.setStrokeCap(Paint.Cap.ROUND);
                tailPaint.setStrokeWidth(dp(2.5f));
                tailPaint.setShader(new LinearGradient(
                        x, dotY - tail, x, dotY,
                        Color.TRANSPARENT,
                        Color.argb((int) (110 * alpha),
                                255, 255, 255),
                        Shader.TileMode.CLAMP));
                canvas.drawLine(x, Math.max(firstY, dotY - tail),
                        x, dotY, tailPaint);
                float haloR = dp(12);
                dotPaint.setShader(new RadialGradient(
                        x, dotY, haloR,
                        Color.argb((int) (80 * alpha),
                                255, 255, 255),
                        Color.TRANSPARENT,
                        Shader.TileMode.CLAMP));
                canvas.drawCircle(x, dotY, haloR, dotPaint);
                dotPaint.setShader(null);
                dotPaint.setColor(Color.argb(
                        (int) (255 * alpha), 255, 255, 255));
                dotPaint.setShadowLayer(dp(3), 0, dp(1),
                        0x33000000);
                canvas.drawCircle(x, dotY, dp(3.2f), dotPaint);
                dotPaint.clearShadowLayer();
            }

            // Lingkaran ikon di atas titik: titik memudar
            // tertutup lingkaran saat melewatinya.
            for (int i = 0; i < centers.length; i++) {
                float cy = centers[i];
                circlePaint.setStyle(Paint.Style.FILL);
                circlePaint.setColor(pal.dark
                        ? pal.surface2 : 0xFFFFFFFF);
                canvas.drawCircle(x, cy, dp(13), circlePaint);
                circlePaint.setStyle(Paint.Style.STROKE);
                circlePaint.setStrokeWidth(
                        Math.max(1, dp(1)));
                circlePaint.setColor(pal.line);
                canvas.drawCircle(x, cy, dp(13), circlePaint);
                drawPipelineGlyph(canvas, x, cy, i);
            }
        }

        private void drawPipelineGlyph(Canvas canvas, float cx,
                                       float cy, int kind) {
            glyphStroke.setColor(pal.text);
            glyphStroke.setStrokeWidth(dp(1.6f));
            glyphFill.setColor(pal.text);
            switch (kind) {
                case 0: { // TRACK INFO: dokumen
                    canvas.drawRoundRect(new RectF(
                            cx - dp(5.5f), cy - dp(7),
                            cx + dp(5.5f), cy + dp(7)),
                            dp(2), dp(2), glyphStroke);
                    for (int i = -1; i <= 1; i++) {
                        float y = cy + i * dp(3.2f);
                        canvas.drawLine(cx - dp(3), y,
                                cx + dp(i == 1 ? 1.5f : 3), y,
                                glyphStroke);
                    }
                    break;
                }
                case 1: { // DECODER: chip
                    canvas.drawRoundRect(new RectF(
                            cx - dp(4.5f), cy - dp(4.5f),
                            cx + dp(4.5f), cy + dp(4.5f)),
                            dp(1.5f), dp(1.5f), glyphStroke);
                    canvas.drawRect(new RectF(
                            cx - dp(1.8f), cy - dp(1.8f),
                            cx + dp(1.8f), cy + dp(1.8f)),
                            glyphFill);
                    for (int i = -1; i <= 1; i++) {
                        float o = i * dp(3.6f);
                        canvas.drawLine(cx + o, cy - dp(7),
                                cx + o, cy - dp(4.5f),
                                glyphStroke);
                        canvas.drawLine(cx + o, cy + dp(4.5f),
                                cx + o, cy + dp(7),
                                glyphStroke);
                        canvas.drawLine(cx - dp(7), cy + o,
                                cx - dp(4.5f), cy + o,
                                glyphStroke);
                        canvas.drawLine(cx + dp(4.5f), cy + o,
                                cx + dp(7), cy + o,
                                glyphStroke);
                    }
                    break;
                }
                case 2: { // RESAMPLER: slider
                    float[] knobX = {-2f, 3f, -3f};
                    for (int i = 0; i < 3; i++) {
                        float y = cy + (i - 1) * dp(5);
                        canvas.drawLine(cx - dp(7), y,
                                cx + dp(7), y, glyphStroke);
                        canvas.drawCircle(cx + dp(knobX[i]), y,
                                dp(2.1f), glyphFill);
                    }
                    break;
                }
                case 3: { // DSP: gelombang
                    glyphStroke.setStrokeWidth(dp(2));
                    float[] hs = {5f, 9f, 13f, 9f, 5f};
                    for (int i = 0; i < 5; i++) {
                        float gx = cx + (i - 2) * dp(3.2f);
                        canvas.drawLine(gx, cy - dp(hs[i]) / 2,
                                gx, cy + dp(hs[i]) / 2,
                                glyphStroke);
                    }
                    break;
                }
                default: { // OUTPUT DEVICE: speaker
                    Path p = new Path();
                    p.moveTo(cx - dp(6.5f), cy - dp(2.5f));
                    p.lineTo(cx - dp(3.5f), cy - dp(2.5f));
                    p.lineTo(cx + dp(0.5f), cy - dp(6));
                    p.lineTo(cx + dp(0.5f), cy + dp(6));
                    p.lineTo(cx - dp(3.5f), cy + dp(2.5f));
                    p.lineTo(cx - dp(6.5f), cy + dp(2.5f));
                    p.close();
                    canvas.drawPath(p, glyphFill);
                    canvas.drawArc(new RectF(
                            cx - dp(1), cy - dp(4.5f),
                            cx + dp(6), cy + dp(4.5f)),
                            -55, 110, false, glyphStroke);
                    canvas.drawArc(new RectF(
                            cx - dp(1), cy - dp(7),
                            cx + dp(8.5f), cy + dp(7)),
                            -55, 110, false, glyphStroke);
                    break;
                }
            }
        }
    }

    private LinearLayout audioCard(Ui.P pal) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(pal.dark ? 0x24FFFFFF : 0x14000000);
        bg.setCornerRadius(dp(20));
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(8); lp.rightMargin = dp(8);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        return card;
    }

    private View audioRow(Ui.P pal, int iconType, String title,
                          String sub, boolean check, boolean enabled,
                          Runnable action) {
        LinearLayout card = audioCard(pal);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(13), dp(16), dp(13));
        FrameLayout circle = new FrameLayout(this);
        GradientDrawable cbg = new GradientDrawable();
        cbg.setShape(GradientDrawable.OVAL);
        cbg.setColor(pal.dark ? 0x2EFFFFFF : 0x1A000000);
        circle.setBackground(cbg);
        IconView icon = new IconView(this, iconType);
        icon.setIconColor(pal.text);
        icon.setStrokeWidthUnits(1.7f);
        circle.addView(icon, centered(dp(22), dp(22)));
        row.addView(circle, new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mLp.leftMargin = dp(14);
        TextView titleTv = text(title, 16.5f, false, pal.text);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(titleTv);
        TextView subTv = text(sub, 13.5f, false, pal.muted);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = dp(2);
        meta.addView(subTv, sLp);
        row.addView(meta, mLp);
        if (check) row.addView(text("\u2713", 20, true, pal.text));
        else row.addView(text("\u203A", 22, false, pal.muted));
        card.addView(row);
        if (!enabled) card.setAlpha(0.5f);
        card.setMinimumHeight(dp(48));
        card.setContentDescription(title + ", " + sub
                + (check ? ", terpilih" : ""));
        card.setSelected(check);
        card.setOnClickListener(v -> action.run());
        return card;
    }

    /**
     * Lihat Artis/Album dari popup pemutar: langsung ke
     * halaman DetailActivity. Akar lama tidak terjadi
     * apa-apa: handBack mengirim {"type","song":{...}}
     * sedangkan MainActivity.handlePending membaca
     * browseId/playlistId/title di level atas (selalu
     * kosong) lalu diam. Sekarang ID dipastikan dulu
     * (artis UC..., album MPREb...; kosong/tertukar dicari
     * ulang lewat nama), Detail dibuka di atas, lalu
     * pemutar ditutup tanpa morph supaya tombol kembali
     * dari halaman artis/album mendarat di halaman utama
     * dengan mini bar, bukan balik ke pemutar penuh.
     */
    private void openArtistAlbum(boolean artist,
                                 final InnerTube.Song cur,
                                 Dialog dialog) {
        if (dialog != null) dialog.dismiss();
        String id = artist ? cur.artistId : cur.albumId;
        boolean sane = artist ? SongMenu.artistIdSane(id)
                : SongMenu.albumIdSane(id);
        if (sane) {
            Api.Item item = new Api.Item();
            item.kind = artist ? "artist" : "album";
            item.browseId = id;
            String cleanArtist = InnerTube.cleanArtistText(
                    nz(cur.artist), nz(cur.artistId));
            String cleanAlbum = InnerTube.cleanAlbumText(
                    nz(cur.album), nz(cur.albumId));
            item.title = artist ? cleanArtist : cleanAlbum;
            item.artist = cleanArtist;
            item.artistId = nz(cur.artistId);
            item.album = cleanAlbum;
            item.albumId = nz(cur.albumId);
            item.displayArtist =
                    InnerTube.cleanDisplayArtistText(
                            nz(cur.displayArtist),
                            nz(cur.artistId));
            item.thumbnail = nz(cur.thumbnail);
            openDetailAndClosePlayer(item);
            return;
        }
        toast(artist ? "Mencari artis…" : "Mencari album…");
        final InnerTube.Song probe =
                InnerTube.Song.fromJson(cur.toJson());
        if (!SongMenu.artistIdSane(probe.artistId)) probe.artistId = "";
        if (!SongMenu.albumIdSane(probe.albumId)) probe.albumId = "";
        Ui.io(() -> {
            Api.Item found = null;
            try {
                found = artist ? Api.resolveArtist(probe)
                        : Api.resolveAlbum(probe);
            } catch (Throwable ignored) {}
            final Api.Item result = found;
            Ui.main(() -> {
                if (finishing || isFinishing()) return;
                if (!cur.videoId.equals(songVid)) return;
                if (result != null
                        && !nz(result.browseId).isEmpty()) {
                    if (nz(result.thumbnail).isEmpty()) {
                        result.thumbnail = nz(cur.thumbnail);
                    }
                    openDetailAndClosePlayer(result);
                } else {
                    toast(artist ? "Halaman artis tidak ditemukan"
                            : "Halaman album tidak ditemukan");
                }
            });
        });
    }

    private void openDetailAndClosePlayer(Api.Item item) {
        try {
            Intent i = new Intent(this, DetailActivity.class);
            i.putExtra("kind", nz(item.kind));
            i.putExtra("browseId", nz(item.browseId));
            i.putExtra("playlistId", nz(item.playlistId));
            i.putExtra("videoId", nz(item.videoId));
            i.putExtra("title", nz(item.title));
            i.putExtra("subtitle", nz(item.subtitle));
            i.putExtra("thumbnail", nz(item.thumbnail));
            i.putExtra("artist", InnerTube.cleanArtistText(
                    nz(item.artist), nz(item.artistId)));
            i.putExtra("artistId", nz(item.artistId));
            i.putExtra("album", InnerTube.cleanAlbumText(
                    nz(item.album), nz(item.albumId)));
            i.putExtra("albumId", nz(item.albumId));
            i.putExtra("displayArtist",
                    InnerTube.cleanDisplayArtistText(
                            nz(item.displayArtist),
                            nz(item.artistId)));
            i.putExtra("params", nz(item.params));
            i.putExtra("pageType", nz(item.pageType));
            i.putExtra("setVideoId", nz(item.setVideoId));
            i.putExtra("musicVideoType",
                    nz(item.musicVideoType));
            i.putExtra("durationSec", item.durationSec);
            i.putExtra("owned", item.owned);
            i.putExtra("ownedKnown", item.ownedKnown);
            if (originTab >= 0) i.putExtra("tab", originTab);
            startActivity(i);
            finishing = true;
            finish();
            overridePendingTransition(0, 0);
        } catch (Throwable t) {
            toast("Halaman gagal dibuka");
        }
    }

    /** Artis tampilan lengkap bila ada (feat./kedua). */
    private static String displayArtist(InnerTube.Song s) {
        if (s == null) return "";
        String display = InnerTube.cleanDisplayArtistText(
                s.displayArtist == null ? "" : s.displayArtist,
                s.artistId == null ? "" : s.artistId);
        if (!display.isEmpty()) return display;
        return InnerTube.cleanArtistText(
                s.artist == null ? "" : s.artist,
                s.artistId == null ? "" : s.artistId);
    }

    private static String nz(String s) { return s == null ? "" : s; }

    /**
     * Host adapter supaya popup pemutar memakai jalur yang
     * sama dengan popup lagu lain (SongMenu.showPlaylists /
     * startRadio) langsung dari pemutar. Jalur lama handBack
     * ke MainActivity.handlePending rusak: addToPlaylist
     * tidak ditangani dan radio hanya pindah tab, lagunya
     * hilang. handlePending sekarang juga diperbaiki sebagai
     * cadangan, tapi pemutar tidak lagi bergantung padanya.
     */
    private Host playerHost() {
        return new Host() {
            @Override public android.content.Context ctx() {
                return PlayerActivity.this;
            }
            @Override public boolean dark() {
                return NativeData.isDark(PlayerActivity.this);
            }
            @Override public int insetTop() { return insetTop; }
            @Override public int insetBottom() { return insetBottom; }
            @Override public void playSongs(
                    java.util.List<InnerTube.Song> songs, int index) {
                if (songs == null || songs.isEmpty()) return;
                try {
                    org.json.JSONArray arr = new org.json.JSONArray();
                    for (InnerTube.Song song : songs) {
                        arr.put(song.toJson());
                    }
                    Intent i = new Intent(PlayerActivity.this,
                            PlayerService.class)
                            .setAction(PlayerService.ACTION_PLAY_QUEUE)
                            .putExtra("queue", arr.toString())
                            .putExtra("index", Math.max(0, Math.min(
                                    index, songs.size() - 1)));
                    if (android.os.Build.VERSION.SDK_INT >= 26) {
                        startForegroundService(i);
                    } else {
                        startService(i);
                    }
                } catch (Throwable t) {
                    toast("Lagu gagal diputar");
                }
            }
            @Override public void playItem(Api.Item item,
                    java.util.List<Api.Item> context) {
                if (item != null && "song".equals(item.kind)) {
                    playSongs(java.util.Collections.singletonList(
                            item.toSong()), 0);
                } else if (item != null) {
                    openItem(item);
                }
            }
            @Override public void openItem(Api.Item item) {
                if (item == null) return;
                if ("song".equals(item.kind)) {
                    playItem(item, null);
                    return;
                }
                openDetailAndClosePlayer(item);
            }
            @Override public void songMenu(InnerTube.Song song) {
                showSongMenu();
            }
            @Override public void toast(String msg) {
                PlayerActivity.this.toast(msg);
            }
            @Override public String accountName() { return ""; }
            @Override public String accountPhoto() { return ""; }
            @Override public void avatarClicked() {}
            @Override public void registerScroll(View scrollView) {}
        };
    }

    // ---- small helpers -------------------------------------------------------------

    private int dp(float v) {
        return Math.round(v * density);
    }

    private static int argb(float alpha) {
        return Color.argb(Math.round(alpha * 255), 255, 255, 255);
    }

    private static String fmt(int sec) {
        sec = Math.max(0, sec);
        int h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        if (h > 0) {
            return h + ":" + (m < 10 ? "0" : "") + m
                    + ":" + (s < 10 ? "0" : "") + s;
        }
        return m + ":" + (s < 10 ? "0" : "") + s;
    }

    /** Sisa waktu dibulatkan ke atas; tidak pernah "-0:00". */
    private static String remLabel(int remMs) {
        if (remMs <= 0) return "0:00";
        return "-" + fmt((remMs + 999) / 1000);
    }

    private void toast(String msg) {
        Toast.makeText(this, Lang.t(this, msg), Toast.LENGTH_SHORT).show();
    }

    // ---- lyrics line + interlude dots views (v1.2.9) ---------------------------
    //
    // Same system as Denny's Music space, not an approximation:
    // word-by-word light sweep (sung text fills white left to
    // right with a feathered edge, upcoming dim), active line
    // slightly larger, inactive lines dimmed + softly blurred,
    // backing vocal as a small line under the main line that
    // appears/disappears with its own animation, singer 1 left /
    // singer 2 right, three-dot interlude inline between lines.

    /**
     * v1.6.6 (Denny): lirik di pemutar live update mengikuti
     * halaman lirik -- kalau kata per kata ya kata per kata
     * (sweep putih berbulu mengikuti timing kata), kalau bait
     * per bait (tanpa timing kata) ya putih semua selama
     * barisnya aktif. Sebelumnya teks polos redup diam.
     */
    class PreviewLyricView extends View {
        // v1.27.6 (Denny): preview bisa menampilkan DUA bait
        // yang tumpang tindih (tanpa backing vocal): bait awal/
        // sustained di atas, bait terbaru di bawah, warna
        // dinamis berbeda + sweep sendiri-sendiri. Slot =
        // satu bait preview (layout/paint sendiri supaya dua
        // bait tidak saling menimpa ukuran/warna paint).
        // Slot lama yang keluar memudar, slot yang bertahan
        // bergeser mulus ke posisi barunya (tidak teleport).
        private class Slot {
            final TextPaint paint =
                    new TextPaint(Paint.ANTI_ALIAS_FLAG);
            final TextPaint backingPaint =
                    new TextPaint(Paint.ANTI_ALIAS_FLAG);
            // v1.6.9 (Denny): romanisasi di bawah preview
            // lirik, ikut kata per kata; backing vocal
            // preview juga kata per kata. Simbol musik
            // kanan-kiri dihilangkan.
            final TextPaint romPaint =
                    new TextPaint(Paint.ANTI_ALIAS_FLAG);
            final TextPaint backingRomPaint =
                    new TextPaint(Paint.ANTI_ALIAS_FLAG);
            LyricsEngine.Line line;
            String text = "";
            StaticLayout layout, romLayout;
            StaticLayout backingLayout, backingRomLayout;
            int[] offs, romOffs, backingOffs, backingRomOffs;
            String romText, backingRomText;
            List<LyricsEngine.Word> mainWords, romWords,
                    backingWordsEff, backingRomWords;
            float backingF = 0f; // v1.8.2 animasi backing
            long backingFrameAt = 0;
            // Keadaan animasi slot: alpha, warna tukar
            // (0 = keluarga col1, 1 = keluarga col2 untuk
            // bait bawah), skala gambar (menghaluskan
            // perubahan ukuran font saat masuk/keluar mode
            // dua bait), posisi Y atas blok.
            float alphaF = 1f, swapF = 0f, drawScaleF = 1f;
            float yCur = 0f, enterDy = 0f, exitY = 0f;
            // v1.29.7: kecepatan pegas geser naik bait/
            // backing + skala. Redaman eksponensial lama
            // mulai dengan kecepatan terbesar di frame
            // pertama lalu melambat, terasa patah di awal;
            // pegas teredam kritis mulai dari diam,
            // mempercepat lalu melambat, dan kecepatan
            // dipertahankan bila target berubah di tengah.
            float yVel = 0f, scaleVel = 0f, backingVel = 0f;
            boolean ySet = false, exiting = false;
            // Slot yang lahir dari transisi interlude
            // memakai redaman lama persis sampai diam:
            // interlude sudah mulus menurut Denny dan
            // tidak diubah sama sekali.
            boolean interludeRise = false;
            // v1.27.10: slot atas yang bait utamanya sudah
            // habis tetapi backing-nya belum: gambar backing
            // saja di atas bait berjalan.
            boolean backingOnly = false;
            int backingGapDp = 12;
            int order = 0, builtMode = -1, blockH = 0;
            float builtScale = 1f;

            Slot() {
                // v1.6.7 ekspresif: besar, miring, tengah,
                // glow warna dinamis cover.
                float sp = getResources().getDisplayMetrics()
                        .scaledDensity;
                paint.setTypeface(Ui.font(getContext(), 700));
                paint.setTextSize(20.5f * sp);
                paint.setTextSkewX(-0.14f);
                paint.setLinearText(false);
                paint.setSubpixelText(false);
                paint.setHinting(Paint.HINTING_ON);
                backingPaint.setTypeface(
                        Ui.font(getContext(), 400));
                backingPaint.setTextSize(13.5f * sp);
                backingPaint.setTextSkewX(-0.14f);
                romPaint.setTypeface(Ui.font(getContext(), 400));
                romPaint.setTextSize(12.5f * sp);
                romPaint.setTextSkewX(-0.14f);
                backingRomPaint.setTypeface(
                        Ui.font(getContext(), 400));
                backingRomPaint.setTextSize(11.5f * sp);
                backingRomPaint.setTextSkewX(-0.14f);
            }
        }

        private final List<Slot> slots = new ArrayList<>();
        private LyricsEngine.Line desiredUpper, desiredLower;
        private String desiredLowerText = "";
        // Dua bait + romanisasi tidak muat walau sudah
        // mengecil sampai batas bawah: tampil bait terbaru
        // saja (fallback), dievaluasi ulang saat lebar
        // berubah / pasangan bait berganti.
        private boolean dualSuppressed = false;
        private boolean layoutsDirty = true;
        private int layoutWidth = -1;
        private int posMs = 0;
        private int col1 = 0xFFFF9EC6, col2 = 0xFFB388FF;
        private boolean wordMode = false;
        private boolean interlude = false;
        // v1.29.1 (Denny): titik interlude tidak lagi
        // boolean instan. interludeF 0..1 didamp seperti
        // alpha/y slot: titik memudar+ membesar masuk
        // selagi bait lama memudar keluar, lalu memudar
        // keluar selagi bait berikut naik+memudar masuk.
        private float interludeF = 0f;
        private boolean reduceSlotAnim = false;
        // Snap (seek/panel/pertama): frame gambar berikut
        // langsung ke target, termasuk fallback dua bait
        // yang baru diketahui saat layout dihitung.
        private boolean snapNextDraw = false;
        private long lastSlotFrameAt = 0;

        PreviewLyricView() {
            super(PlayerActivity.this);
        }

        String text() { return desiredLowerText; }

        void setDynamic(int c1, int c2) {
            col1 = c1; col2 = c2; invalidate();
        }

        void setWordMode(boolean v) {
            // Mode dikunci per lagu/sumber di updatePreview;
            // effectiveWords hanya memakai timing kata asli,
            // jadi bait per bait tidak dipaksakan kata
            // perkata dan sebaliknya.
            if (v != wordMode) wordMode = v;
        }

        private int[] wordOffsets(String t,
                                  List<LyricsEngine.Word> words) {
            if (words == null || words.isEmpty()) return null;
            int[] out = new int[words.size() * 2];
            int cursor = 0;
            for (int i = 0; i < words.size(); i++) {
                String w = words.get(i).text;
                int at = t.indexOf(w, cursor);
                if (at < 0) at = t.indexOf(w);
                if (at < 0) at = Math.min(cursor, t.length());
                out[i * 2] = at;
                out[i * 2 + 1] = Math.min(t.length(), at + w.length());
                cursor = out[i * 2 + 1];
            }
            return out;
        }

        // Romanisasi per kata timed (sweep sinkron persis),
        // sama seperti halaman lirik; null = tidak perlu.
        private String[] buildRom(String t,
                                  List<LyricsEngine.Word> words,
                                  List<LyricsEngine.Word>[] wordsOut) {
            wordsOut[0] = null;
            if (t == null || t.trim().isEmpty()
                    || !Romanizer.needsRomanization(t)) {
                return null;
            }
            if (words != null && !words.isEmpty()) {
                StringBuilder orig = new StringBuilder();
                StringBuilder rom = new StringBuilder();
                List<LyricsEngine.Word> rw = new ArrayList<>();
                for (LyricsEngine.Word w : words) {
                    String r = Romanizer.romanize(w.text);
                    if (r == null || r.trim().isEmpty()) r = w.text;
                    if (orig.length() > 0) {
                        orig.append(' ');
                        rom.append(' ');
                    }
                    orig.append(w.text);
                    rom.append(r);
                    rw.add(new LyricsEngine.Word(w.startMs, w.endMs, r));
                }
                if (Romanizer.shouldShow(t, rom.toString())) {
                    wordsOut[0] = rw;
                    return new String[]{rom.toString()};
                }
            }
            String r = Romanizer.romanize(t);
            if (!Romanizer.shouldShow(t, r)) return null;
            return new String[]{r};
        }


        /** Timing kata konsisten: bila sumber hanya sinkron
         *  per baris, bagi durasi baris ke kata-kata menurut
         *  panjangnya, jadi preview selalu kata perkata dan
         *  tidak pernah sebaris menyala semua sekaligus. */
        private List<LyricsEngine.Word> effectiveWords(
                String t, List<LyricsEngine.Word> words,
                int startMs, int endMs) {
            // Sama halaman lirik: sweep selalu berjalan kata
            // perkata. Timing kata asli dipakai bila sehat dan
            // mencakup seluruh teks; bila tidak ada/rusak/
            // sebagian, durasi baris dibagi ke kata menurut
            // panjangnya -- tidak pernah sebaris menyala semua
            // padahal halaman liriknya kata perkata.
            if (t == null || t.trim().isEmpty()) return words;
            if (words != null && !words.isEmpty()) {
                int[] o = wordOffsets(t, words);
                boolean ok = o != null
                        && o[0] <= 2
                        && o[o.length - 1] >= t.trim().length() - 2;
                if (ok) for (int i = 1; i < words.size(); i++) {
                    if (o[i * 2] < o[(i - 1) * 2 + 1]
                            || words.get(i).startMs
                                    < words.get(i - 1).startMs) {
                        ok = false;
                    }
                }
                if (ok && words.get(words.size() - 1).startMs
                        <= words.get(0).startMs) ok = false;
                if (true) {
                    // Timing kata ASLI dipakai apa adanya
                    // (normalisasi end saja), tidak diganti
                    // pembagian karangan.
                    // Normalisasi salinan: end kosong/rusak
                    // diisi start kata berikut / akhir baris,
                    // supaya sweep tidak meloncat sebaris.
                    List<LyricsEngine.Word> out = new ArrayList<>();
                    for (int i = 0; i < words.size(); i++) {
                        LyricsEngine.Word w = words.get(i);
                        int wEnd = w.endMs > w.startMs ? w.endMs
                                : i + 1 < words.size()
                                        ? words.get(i + 1).startMs
                                        : Math.max(endMs,
                                                w.startMs + 400);
                        out.add(new LyricsEngine.Word(
                                w.startMs, Math.max(wEnd,
                                        w.startMs + 60), w.text));
                    }
                    return out;
                }
            }
            // Bait per bait (tanpa timing kata asli) JANGAN
            // dipaksakan kata perkata: null = sebaris utuh
            // menyala selama baris aktif, sama halaman lirik.
            return null;
        }

        private void fillSlot(Slot s, LyricsEngine.Line l,
                              String t) {
            s.line = l;
            s.text = t == null ? "" : t;
            s.layout = null;
            s.romLayout = null;
            s.backingLayout = null;
            s.backingRomLayout = null;
            s.builtMode = -1;
            s.blockH = 0;
            s.backingF = 0f;
            s.backingVel = 0f;
            s.backingFrameAt = 0;
            s.mainWords = l == null ? null
                    : effectiveWords(s.text, l.words,
                            l.startMs, l.mainEndMs());
            s.offs = s.mainWords == null ? null
                    : wordOffsets(s.text, s.mainWords);
            @SuppressWarnings("unchecked")
            List<LyricsEngine.Word>[] rw = new List[1];
            String[] rom = l == null ? null
                    : buildRom(s.text, l.words, rw);
            s.romText = rom == null ? null : rom[0];
            s.romWords = rw[0];
            if (s.romText != null && l != null)
                s.romWords = effectiveWords(s.romText, s.romWords,
                        l.startMs, l.mainEndMs());
            s.romOffs = s.romText == null ? null
                    : wordOffsets(s.romText, s.romWords);
            @SuppressWarnings("unchecked")
            List<LyricsEngine.Word>[] brw = new List[1];
            String[] brom = l == null || !l.hasBacking() ? null
                    : buildRom(l.backingText.trim(),
                            l.backingWords, brw);
            s.backingRomText = brom == null ? null : brom[0];
            s.backingRomWords = brw[0];
            if (s.backingRomText != null && l != null)
                s.backingRomWords = effectiveWords(
                        s.backingRomText, s.backingRomWords,
                        l.backingStartMs, backingEndEff(l) + 200);
            s.backingRomOffs = s.backingRomText == null ? null
                    : wordOffsets(s.backingRomText,
                            s.backingRomWords);
            s.backingWordsEff = l == null || !l.hasBacking()
                    ? null
                    : effectiveWords(l.backingText.trim(),
                            l.backingWords, l.backingStartMs,
                            backingEndEff(l) + 200);
            s.backingOffs = s.backingWordsEff == null ? null
                    : wordOffsets(l.backingText.trim(),
                            s.backingWordsEff);
        }

        private boolean backingActiveAt(Slot s, int pos) {
            return s.line != null && s.line.hasBacking()
                    && pos >= s.line.backingStartMs - 250
                    && pos < backingEndEff(s.line) + 200;
        }

        private void updateContentDescription() {
            StringBuilder cd = new StringBuilder();
            if (desiredUpper != null) {
                cd.append(desiredUpper.text).append(". ");
                if (desiredUpper.hasBacking())
                    cd.append("Backing: ")
                            .append(desiredUpper.backingText)
                            .append(". ");
            }
            cd.append(desiredLowerText);
            if (desiredLower != null
                    && desiredLower.hasBacking())
                cd.append(". Backing: ")
                        .append(desiredLower.backingText);
            setContentDescription(cd.toString());
        }

        /** Satu bait saja, langsung (snap): teks awal /
         *  preload interlude. */
        void setLine(LyricsEngine.Line l, String t) {
            interlude = false;
            interludeF = 0f;
            desiredUpper = null;
            desiredLower = l;
            desiredLowerText = t == null ? "" : t;
            slots.clear();
            Slot s = new Slot();
            fillSlot(s, l, desiredLowerText);
            s.alphaF = 1f;
            s.swapF = 0f;
            s.yVel = 0f;
            s.scaleVel = 0f;
            s.backingVel = 0f;
            s.interludeRise = false;
            s.backingF = backingActiveAt(s, posMs) ? 1f : 0f;
            slots.add(s);
            dualSuppressed = false;
            layoutsDirty = true;
            lastSlotFrameAt = 0;
            snapNextDraw = true;
            updateContentDescription();
            invalidate();
        }

        // v1.27.3: bangun kata/roman/backing + layout baris
        // berikut selagi titik interlude tampil, supaya frame
        // bait pertama tidak menanggung kerja itu (patah).
        void preloadLine(LyricsEngine.Line l) {
            if (l == null) return;
            if (desiredUpper == null && desiredLower == l)
                return;
            // v1.29.1: bait lama TIDAK dibuang seketika
            // (dulu setLine membersihkan slot, bait pop
            // hilang dan titik pop muncul). Bait lama
            // jadi slot keluar yang memudar+naik, bait
            // berikut disiapkan tersembunyi (alpha 0)
            // supaya layout-nya siap sebelum mulai.
            reduceSlotAnim =
                    Ui.reduceAnimations(getContext());
            Slot next = null;
            for (Slot cand : slots) {
                if (cand.line == l && next == null) {
                    next = cand;
                } else if (!cand.exiting) {
                    cand.exiting = true;
                    cand.interludeRise = true;
                    cand.yVel = 0f;
                    cand.scaleVel = 0f;
                    cand.exitY = cand.ySet
                            ? cand.yCur - dp(6) : 0f;
                    cand.order = 90;
                }
            }
            desiredUpper = null;
            desiredLower = l;
            desiredLowerText = l.text == null ? "" : l.text;
            dualSuppressed = false;
            if (next == null) {
                next = new Slot();
                fillSlot(next, l, desiredLowerText);
                slots.add(next);
            } else if (!next.text.equals(desiredLowerText)) {
                fillSlot(next, l, desiredLowerText);
            }
            next.alphaF = 0f;
            next.swapF = 0f;
            next.yVel = 0f;
            next.scaleVel = 0f;
            next.backingVel = 0f;
            next.interludeRise = true;
            next.backingF = 0f;
            next.backingOnly = false;
            next.exiting = false;
            next.order = 0;
            while (slots.size() > 4) {
                Slot weakest = null;
                for (Slot cand : slots) {
                    if (!cand.exiting) continue;
                    if (weakest == null
                            || cand.alphaF < weakest.alphaF)
                        weakest = cand;
                }
                if (weakest == null) break;
                slots.remove(weakest);
            }
            layoutsDirty = true;
            snapNextDraw = false;
            lastSlotFrameAt = 0;
            updateContentDescription();
            if (getWidth() > 0) ensureLayout(getWidth());
            invalidate();
        }

        boolean hasLine(LyricsEngine.Line l, String t) {
            return l != null && l == desiredLower && t != null
                    && t.equals(desiredLowerText);
        }

        /**
         * v1.27.6: pasang bait preview yang diinginkan:
         * upper != null = dua bait tumpang tindih (upper di
         * atas, lower di bawah); upper == null = satu bait
         * (lower, boleh teks polos bila lower == null).
         * Slot bait yang sama dipakai ulang supaya posisinya
         * bergeser mulus; bait baru muncul dari bawah,
         * bait yang keluar memudar ke atas. animate=false
         * (pertama/seek jauh/panel/morph) = snap persis.
         */
        void setPreviewLines(LyricsEngine.Line upper,
                             LyricsEngine.Line lower,
                             String lowerText, int pos,
                             boolean animate,
                             boolean fromInterlude,
                             boolean forceClear) {
            posMs = pos;
            reduceSlotAnim = Ui.reduceAnimations(getContext());
            if (forceClear) slots.clear();
            // Snap (seek jauh/panel/morph/ganti lagu):
            // titik ikut snap hilang. Transisi interlude
            // normal animate=true: interludeF memudar
            // keluar berbarengan bait naik (onDraw).
            if (!animate || forceClear) interludeF = 0f;
            desiredUpper = upper;
            desiredLower = lower;
            desiredLowerText = lowerText == null ? "" : lowerText;
            dualSuppressed = false;
            LyricsEngine.Line[] dLines = upper != null
                    ? new LyricsEngine.Line[]{upper, lower}
                    : new LyricsEngine.Line[]{lower};
            String[] dTexts = upper != null
                    ? new String[]{upper.text, desiredLowerText}
                    : new String[]{desiredLowerText};
            List<Slot> matched = new ArrayList<>();
            boolean reusedAny = false;
            for (int i = 0; i < dLines.length; i++) {
                Slot s = null;
                for (Slot cand : slots) {
                    if (matched.contains(cand)) continue;
                    boolean same = dLines[i] != null
                            ? cand.line == dLines[i]
                            : cand.line == null
                                    && cand.text.equals(dTexts[i]);
                    if (same) { s = cand; break; }
                }
                float swapTarget =
                        dLines.length == 2 && i == 1 ? 1f : 0f;
                if (s == null) {
                    s = new Slot();
                    fillSlot(s, dLines[i], dTexts[i]);
                    // v1.27: dari interlude muncul lembut
                    // (alpha 0,35, naik 6dp, tanpa skala);
                    // pergantian bait biasa alpha 0, naik
                    // 14dp, skala 0,985 seperti sebelumnya.
                    s.alphaF = animate
                            ? (fromInterlude ? 0.35f : 0f) : 1f;
                    s.enterDy = animate
                            ? dp(fromInterlude ? 6 : 14) : 0;
                    s.drawScaleF = animate && !fromInterlude
                            ? 0.985f : 1f;
                    s.swapF = swapTarget;
                    s.yVel = 0f;
                    s.scaleVel = 0f;
                    s.backingVel = 0f;
                    s.interludeRise = fromInterlude;
                    s.backingF = !animate
                            && backingActiveAt(s, pos) ? 1f : 0f;
                    slots.add(s);
                } else {
                    reusedAny = true;
                    if (!s.text.equals(dTexts[i]))
                        fillSlot(s, dLines[i], dTexts[i]);
                    if (!animate) {
                        s.alphaF = 1f;
                        s.ySet = false;
                        s.enterDy = 0f;
                        s.drawScaleF = 1f;
                        s.yVel = 0f;
                        s.scaleVel = 0f;
                        s.backingVel = 0f;
                        s.interludeRise = false;
                        s.swapF = swapTarget;
                        s.backingF = backingActiveAt(s, pos)
                                ? 1f : 0f;
                    } else if (fromInterlude
                            && dLines.length == 1) {
                        // Bait hasil preload interlude: mulai
                        // dari alpha/geser lembut v1.27.
                        s.interludeRise = true;
                        s.yVel = 0f;
                        s.scaleVel = 0f;
                        s.alphaF = 0.35f;
                        if (s.ySet) s.yCur += dp(6);
                        else s.enterDy = dp(6);
                    }
                }
                if (animate && !fromInterlude)
                    s.interludeRise = false;
                s.order = i;
                s.exiting = false;
                boolean newBackingOnly = dLines.length == 2
                        && i == 0 && dLines[i] != null
                        && previewBackingActiveAt(dLines[i], pos)
                        && !previewMainActiveAt(dLines[i], pos);
                // v1.28 (Denny): pas bait utama habis dan
                // tinggal backing-nya, backing jangan loncat
                // ke atas seketika. Geser titik awal slot
                // sebesar tinggi bait utama + jaraknya supaya
                // backing tetap di posisi layar yang sama,
                // lalu naik mulus ke target barunya (animasi
                // yang sama, hanya dimulusin).
                if (newBackingOnly != s.backingOnly && s.ySet
                        && s.layout != null && animate) {
                    float mainH = s.layout.getHeight()
                            + (s.romLayout != null
                                    ? dp(2) + s.romLayout
                                            .getHeight() : 0)
                            + dp(s.backingGapDp);
                    s.yCur += newBackingOnly ? mainH : -mainH;
                }
                s.backingOnly = newBackingOnly;
                // Backing yang sudah berjalan saat pasangan
                // terbentuk tampil penuh seketika, tidak
                // memudar masuk terlambat.
                if (backingActiveAt(s, pos)
                        && (i == 0 || dLines.length == 1
                                || pos > dLines[i].backingStartMs
                                        + 300)) {
                    s.backingF = 1f;
                    s.backingVel = 0f;
                }
                matched.add(s);
            }
            // Slot yang tidak lagi diinginkan: keluar
            // memudar bila ada bait yang bertahan (dua->satu,
            // bait bawah sustained berganti). Bila tidak ada
            // bait bertahan (satu->satu biasa, seek, snap)
            // slot lama langsung hilang seperti transisi
            // lama, tanpa crossfade teks ganda.
            List<Slot> drop = new ArrayList<>();
            for (Slot s : slots) {
                if (matched.contains(s)) continue;
                if (!animate || !reusedAny) {
                    drop.add(s);
                } else {
                    if (!s.exiting) {
                        s.exiting = true;
                        s.exitY = s.ySet ? s.yCur - dp(6) : 0f;
                    }
                    if (!fromInterlude) s.interludeRise = false;
                    s.order = 90;
                }
            }
            slots.removeAll(drop);
            // Pergantian bait sangat cepat tidak menumpuk
            // slot keluar tanpa batas.
            while (slots.size() > 4) {
                Slot weakest = null;
                for (Slot s : slots) {
                    if (!s.exiting) continue;
                    if (weakest == null
                            || s.alphaF < weakest.alphaF)
                        weakest = s;
                }
                if (weakest == null) break;
                slots.remove(weakest);
            }
            layoutsDirty = true;
            // v1.29.7: jangan reset jam frame di sini.
            // Reset membuat frame pertama selalu dianggap
            // 16ms walau baru saja digambar 2ms lalu,
            // jadi langkah naik pertama kebesaran.
            snapNextDraw = !animate;
            updateContentDescription();
            invalidate();
        }

        void setInterlude(boolean v) {
            if (v == interlude) return;
            interlude = v;
            // Kurangi animasi: titik snap seperti dulu.
            // Selain itu interludeF didamp di onDraw
            // (masuk dan keluar sama-sama mulus).
            if (Ui.reduceAnimations(getContext())) {
                interludeF = v ? 1f : 0f;
            }
            lastSlotFrameAt = 0;
            invalidate();
        }

        void setPos(int pos) {
            if (pos == posMs) return;
            posMs = pos;
            if (interlude || desiredUpper != null
                    || desiredLower != null) invalidate();
        }

        private StaticLayout makeLayout(String t, TextPaint tp,
                                        int width, int maxLines) {
            return StaticLayout.Builder
                    .obtain(t, 0, t.length(), tp, Math.max(1, width))
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setMaxLines(maxLines)
                    .setEllipsize(TextUtils.TruncateAt.END)
                    .setIncludePad(true)
                    .setLineSpacing(0, 1.12f)
                    .build();
        }

        /**
         * Denny (2026-12-28): lirik preview ada yang putus di
         * beberapa bait -- huruf mengecil otomatis sampai
         * seluruh baris muat di ruangnya, tidak dipotong
         * ellipsis. Ukuran dasar tetap; hanya bait panjang
         * yang mengecil, bait normal tidak berubah.
         */
        private StaticLayout fitLayout(String t, TextPaint tp,
                                       float baseSp, int width,
                                       int maxLines) {
            float sp = getResources().getDisplayMetrics().scaledDensity;
            StaticLayout lay = null;
            for (float scale = 1f; scale >= 0.48f; scale -= 0.04f) {
                tp.setTextSize(baseSp * scale * sp);
                lay = makeLayout(t, tp, width, maxLines);
                boolean cut = false;
                for (int i = 0; i < lay.getLineCount(); i++) {
                    if (lay.getEllipsisCount(i) > 0) cut = true;
                }
                if (!cut) return lay;
            }
            return lay;
        }

        private Slot slotFor(LyricsEngine.Line l, String t) {
            Slot fallback = null;
            for (Slot s : slots) {
                boolean same = l != null
                        ? s.line == l
                        : s.line == null && s.text.equals(
                                t == null ? "" : t);
                if (!same) continue;
                if (!s.exiting) return s;
                if (fallback == null) fallback = s;
            }
            return fallback;
        }

        /** Bangun layout satu slot. dual = mode dua bait:
         *  backing tidak digambar (pasangan dua bait hanya
         *  bila tidak ada backing vocal) dan ukuran dasar
         *  diskala supaya kedua bait + romanisasi muat. */
        private void buildSlotLayouts(Slot s, int w,
                                      boolean dual, float scale) {
            s.layout = fitLayout(s.text, s.paint,
                    20.5f * scale, w, 2);
            s.romLayout = s.romText == null ? null
                    : fitLayout(s.romText, s.romPaint,
                            12.5f * scale, w, 2);
            // v1.27.10: backing ikut digambar juga di mode
            // dua bait (di atas bait berjalan untuk bait
            // sebelumnya, di bawahnya untuk bait berjalan),
            // diskala sebanding supaya muat ruang tetap.
            if (s.line != null && s.line.hasBacking()) {
                s.backingLayout = fitLayout(
                        "(" + s.line.backingText.trim() + ")",
                        s.backingPaint, 13.5f * scale, w, 1);
                s.backingRomLayout = s.backingRomText == null
                        ? null
                        : fitLayout(s.backingRomText,
                                s.backingRomPaint,
                                11.5f * scale, w, 1);
            } else {
                s.backingLayout = null;
                s.backingRomLayout = null;
            }
            s.backingGapDp = s.romLayout != null ? 3
                    : dual ? 6 : 12;
            int h;
            if (s.backingOnly && s.backingLayout != null) {
                h = s.backingLayout.getHeight();
                if (s.backingRomLayout != null)
                    h += dp(2) + s.backingRomLayout.getHeight();
            } else {
                h = s.layout.getHeight();
                if (s.romLayout != null)
                    h += dp(2) + s.romLayout.getHeight();
                if (s.backingLayout != null) {
                    h += dp(s.backingGapDp)
                            + s.backingLayout.getHeight();
                    if (s.backingRomLayout != null)
                        h += dp(2)
                                + s.backingRomLayout.getHeight();
                }
            }
            s.blockH = h;
            s.builtMode = dual ? 1 : 0;
            s.builtScale = scale;
        }

        /** Ukuran font berubah karena masuk/keluar mode dua
         *  bait: mulai dari skala gambar lama supaya huruf
         *  mengecil/membesar mulus, bukan pop. */
        private void applyScaleSmoothing(Slot s, int oldMode,
                                         float oldScale,
                                         float newScale) {
            if (oldMode < 0 || oldScale <= 0 || newScale <= 0)
                return;
            if (Math.abs(oldScale - newScale) < 0.001f) return;
            float ratio = Math.max(0.75f, Math.min(1.33f,
                    oldScale / newScale));
            s.drawScaleF = Math.max(0.75f, Math.min(1.33f,
                    s.drawScaleF * ratio));
        }

        private void ensureLayout(int width) {
            if (width <= 0) return;
            if (!layoutsDirty && width == layoutWidth) return;
            layoutWidth = width;
            layoutsDirty = false;
            int w = Math.max(1, width - dp(16));
            Slot upper = desiredUpper == null ? null
                    : slotFor(desiredUpper, desiredUpper.text);
            Slot lower = slotFor(desiredLower, desiredLowerText);
            if (lower == null) return;
            int lowerOldMode = lower.builtMode;
            float lowerOldScale = lower.builtScale;
            if (upper == null) {
                dualSuppressed = false;
                // Satu bait: persis perilaku lama (20,5sp,
                // romanisasi, backing + romanisasi backing,
                // mengecil otomatis bila baris panjang).
                buildSlotLayouts(lower, w, false, 1f);
                applyScaleSmoothing(lower, lowerOldMode,
                        lowerOldScale, 1f);
                return;
            }
            int upperOldMode = upper.builtMode;
            float upperOldScale = upper.builtScale;
            int avail = (getHeight() > 0 ? getHeight()
                    : dp(124)) - dp(4);
            float scale = 1f;
            buildSlotLayouts(upper, w, true, scale);
            buildSlotLayouts(lower, w, true, scale);
            int total = upper.blockH + dp(6) + lower.blockH;
            if (total > avail) {
                // Romanisasi/backing ikut tampil: kecilkan
                // kedua bait sebanding sampai muat di 124dp
                // (batas bawah 0,44; backing tidak dibuang).
                scale = Math.max(0.44f, Math.min(1f,
                        avail / (float) total));
                while (true) {
                    buildSlotLayouts(upper, w, true, scale);
                    buildSlotLayouts(lower, w, true, scale);
                    total = upper.blockH + dp(6)
                            + lower.blockH;
                    if (total <= avail || scale <= 0.44f)
                        break;
                    scale = Math.max(0.44f, scale - 0.04f);
                }
            }
            // Pasangan dengan backing vocal tidak pernah
            // ditekan jadi satu bait: itu memotong backing
            // sebelum habis (cacat yang Denny laporkan).
            dualSuppressed = total > avail
                    && !upper.line.hasBacking()
                    && !lower.line.hasBacking();
            if (dualSuppressed) {
                // Benar-benar tidak muat: bait terbaru saja
                // ukuran penuh + romanisasinya, bait atas
                // memudar keluar.
                buildSlotLayouts(lower, w, false, 1f);
            }
            applyScaleSmoothing(upper, upperOldMode,
                    upperOldScale, scale);
            applyScaleSmoothing(lower, lowerOldMode,
                    lowerOldScale, dualSuppressed ? 1f : scale);
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int width = MeasureSpec.getSize(wSpec);
            if (width <= 0) width = dp(300);
            ensureLayout(width);
            // Ruang tetap: 2 baris utama + backing vocal /
            // dua bait tumpang tindih.
            setMeasuredDimension(width, dp(124));
        }

        private int lerpColor(int a, int b, float f) {
            f = Math.max(0f, Math.min(1f, f));
            return Color.argb(
                    Math.round(Color.alpha(a)
                            + (Color.alpha(b)
                                    - Color.alpha(a)) * f),
                    Math.round(Color.red(a)
                            + (Color.red(b)
                                    - Color.red(a)) * f),
                    Math.round(Color.green(a)
                            + (Color.green(b)
                                    - Color.green(a)) * f),
                    Math.round(Color.blue(a)
                            + (Color.blue(b)
                                    - Color.blue(a)) * f));
        }

        private float damp(float cur, float target, float dtMs,
                           float tauMs, float eps) {
            if (Math.abs(target - cur) <= eps) return target;
            float out = cur + (target - cur)
                    * (1f - (float) Math.exp(-dtMs / tauMs));
            return Math.abs(target - out) <= eps ? target : out;
        }

        // v1.29.7: pegas teredam kritis analitik untuk
        // geser naik bait/backing (animasi yang sama,
        // hanya dimuluskan): kecepatan awal nol, tidak
        // overshoot, kecepatan dipertahankan saat target
        // berubah, stabil di dt berapa pun. Mengembalikan
        // {posisi, kecepatan per detik}.
        private float[] spring(float cur, float vel,
                               float target, float dtMs,
                               float omega, float eps) {
            float t = Math.max(0f, dtMs) / 1000f;
            float d = cur - target;
            // Kecepatan menuju target dibatasi supaya
            // target yang berubah mendadak tidak membuat
            // bait melewati target lalu balik (memantul).
            float maxVel = omega * Math.abs(d);
            if (vel * d < 0f && Math.abs(vel) > maxVel)
                vel = Math.signum(vel) * maxVel;
            float e = (float) Math.exp(-omega * t);
            float a = vel + omega * d;
            float next = target + (d + a * t) * e;
            float nextVel = (vel - omega * a * t) * e;
            if (Math.abs(target - next) <= eps
                    && Math.abs(nextVel) <= eps * omega) {
                return new float[]{target, 0f};
            }
            return new float[]{next, nextVel};
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            // v1.29.1: satu dt bersama untuk slot dan
            // titik interlude, supaya crossfade-nya
            // seirama (tau mirip alpha slot 140ms).
            long nowMs = SystemClock.elapsedRealtime();
            float dt = lastSlotFrameAt == 0 ? 16f
                    : Math.min(100f, Math.max(0f,
                            nowMs - lastSlotFrameAt));
            lastSlotFrameAt = nowMs;
            float interludeTarget = interlude ? 1f : 0f;
            if (reduceSlotAnim
                    || Ui.reduceAnimations(getContext())) {
                interludeF = interludeTarget;
            } else {
                interludeF = damp(interludeF,
                        interludeTarget, dt, 150f, 0.01f);
            }
            ensureLayout(getWidth());
            Slot upper = desiredUpper == null ? null
                    : slotFor(desiredUpper, desiredUpper.text);
            Slot lower = slotFor(desiredLower, desiredLowerText);
            boolean dual = upper != null && lower != null
                    && !dualSuppressed;
            List<Slot> present = new ArrayList<>();
            if (dual) {
                present.add(upper);
                present.add(lower);
            } else if (lower != null) {
                present.add(lower);
            }
            if (present.isEmpty() && slots.isEmpty()) return;
            // v1.8.1 (Denny): blok dipusatkan vertikal di
            // ruang 124dp, tidak kepotong tepi cover. Dua
            // bait: blok gabungan dipusatkan, bait awal di
            // atas, bait terbaru di bawahnya (mock panel 1).
            int height = getHeight() > 0 ? getHeight() : dp(124);
            float upperY = 0f, lowerY = 0f;
            if (dual) {
                int total = upper.blockH + dp(6) + lower.blockH;
                upperY = Math.max(dp(4), (height - total) / 2f);
                lowerY = upperY + upper.blockH + dp(6);
            } else if (lower != null) {
                lowerY = Math.max(dp(4),
                        (height - lower.blockH) / 2f);
            }
            boolean needFrame = interludeF != interludeTarget;
            List<Slot> remove = new ArrayList<>();
            for (Slot s : slots) {
                boolean isPresent = present.contains(s);
                // Selagi interlude bait berikut yang
                // sudah di-preload tetap tersembunyi;
                // bait lama keluar memudar ke 0.
                float alphaTarget = interlude ? 0f
                        : isPresent ? 1f : 0f;
                // Bait bawah keluarga warna col2, bait atas/
                // tunggal keluarga col1; bait bawah yang
                // bertahan sendirian warnanya beralih mulus
                // kembali ke col1.
                float swapTarget = dual && s == lower ? 1f
                        : isPresent ? 0f : s.swapF;
                float yTarget;
                if (dual && s == upper) {
                    yTarget = upperY;
                } else if (isPresent) {
                    yTarget = lowerY;
                } else {
                    if (!s.exiting) {
                        s.exiting = true;
                        s.exitY = s.ySet
                                ? s.yCur - dp(6) : 0f;
                    }
                    yTarget = s.exitY;
                }
                if (isPresent) s.exiting = false;
                if (!s.ySet) {
                    s.yCur = yTarget + s.enterDy;
                    s.enterDy = 0f;
                    s.ySet = true;
                }
                if (reduceSlotAnim || snapNextDraw) {
                    s.alphaF = alphaTarget;
                    s.swapF = swapTarget;
                    s.yCur = yTarget;
                    s.drawScaleF = 1f;
                    s.yVel = 0f;
                    s.scaleVel = 0f;
                    s.interludeRise = false;
                } else if (s.interludeRise || interlude) {
                    // Transisi interlude persis seperti
                    // sebelumnya (sudah mulus): redaman
                    // lama untuk alpha/swap/y/skala.
                    s.alphaF = damp(s.alphaF, alphaTarget,
                            dt, 140f, 0.01f);
                    s.swapF = damp(s.swapF, swapTarget,
                            dt, 150f, 0.01f);
                    s.yCur = damp(s.yCur, yTarget,
                            dt, 190f, 0.5f);
                    s.drawScaleF = damp(s.drawScaleF, 1f,
                            dt, 130f, 0.002f);
                    s.yVel = 0f;
                    s.scaleVel = 0f;
                    if (s.yCur == yTarget
                            && s.drawScaleF == 1f)
                        s.interludeRise = false;
                } else {
                    s.alphaF = damp(s.alphaF, alphaTarget,
                            dt, 140f, 0.01f);
                    s.swapF = damp(s.swapF, swapTarget,
                            dt, 150f, 0.01f);
                    // dt dibatasi 34ms: frame yang telat
                    // tidak membuat bait melompat mengejar;
                    // geraknya melambat sebentar, bukan
                    // patah. Pegas analitik tetap stabil.
                    float sdt = Math.min(dt, 34f);
                    float[] y = spring(s.yCur, s.yVel,
                            yTarget, sdt, 11f, 0.2f);
                    s.yCur = y[0];
                    s.yVel = y[1];
                    float[] sc = spring(s.drawScaleF,
                            s.scaleVel, 1f, sdt, 12f, 0.001f);
                    s.drawScaleF = sc[0];
                    s.scaleVel = sc[1];
                }
                if (s.alphaF != alphaTarget
                        || s.swapF != swapTarget
                        || s.yCur != yTarget
                        || s.yVel != 0f
                        || s.drawScaleF != 1f
                        || s.scaleVel != 0f) needFrame = true;
                if (!isPresent && s.alphaF <= 0.01f)
                    remove.add(s);
            }
            slots.removeAll(remove);
            int w = Math.max(1, getWidth() - dp(16));
            // Slot keluar digambar dulu, slot tampil di
            // atasnya (crossfade bait bawah sustained).
            for (int pass = 0; pass < 2; pass++) {
                for (Slot s : slots) {
                    if (present.contains(s) != (pass == 1))
                        continue;
                    if (drawSlot(canvas, s, w))
                        needFrame = true;
                }
            }
            // Titik interlude digambar di atas slot yang
            // sedang crossfade, alpha+skala mengikuti
            // interludeF: masuk mulus, keluar mulus
            // selagi bait berikut naik.
            if (interludeF > 0.01f) {
                Paint dp2 = new Paint(Paint.ANTI_ALIAS_FLAG);
                float cx = getWidth() / 2f;
                float cy = getHeight() / 2f;
                float enterScale = 0.85f + 0.15f * interludeF;
                for (int i = 0; i < 3; i++) {
                    double ph = (posMs % 1200) / 1200.0
                            * Math.PI * 2 - i * 0.9;
                    float pulse = (float) (0.55 + 0.45
                            * Math.max(0, Math.sin(ph)));
                    dp2.setColor(withAlpha(
                            i == 1 ? col1 : col2,
                            (0.35f + 0.6f * pulse)
                                    * interludeF));
                    canvas.drawCircle(cx + (i - 1) * dp(34), cy,
                            dp(9) * (0.7f + 0.45f * pulse)
                                    * enterScale, dp2);
                }
            }
            snapNextDraw = false;
            if (needFrame) postInvalidateDelayed(16);
        }

        /** Gambar satu bait; true bila backing masih
         *  beranimasi dan butuh frame berikut. */
        private boolean drawSlot(Canvas canvas, Slot s, int w) {
            if (s.alphaF <= 0.01f || s.layout == null
                    || s.text.isEmpty()) return false;
            boolean needFrame = false;
            int save = canvas.save();
            canvas.translate(dp(8), s.yCur);
            if (s.drawScaleF != 1f) {
                canvas.translate(w / 2f, s.blockH / 2f);
                canvas.scale(s.drawScaleF, s.drawScaleF);
                canvas.translate(-w / 2f, -s.blockH / 2f);
            }
            // Satu lapis tegas per bagian: bagian belum
            // dinyanyikan redup, bagian sudah terang, potong
            // miring ikut skew huruf. Tanpa gambar ganda di
            // bawah teks terang (akar kabut "night"), tanpa
            // shadow/saveLayer/DST_OUT.
            s.paint.clearShadowLayer();
            boolean backingOnly = s.backingOnly
                    && s.backingLayout != null;
            boolean active = false;
            if (s.line != null) {
                int spanEnd = s.line.effectiveEndMs();
                if (spanEnd <= s.line.startMs)
                    spanEnd = s.line.startMs + 4000;
                active = posMs >= s.line.startMs
                        && posMs < spanEnd;
            }
            // Warna solid tegas, bukan gradien alpha rendah.
            // swapF menukar keluarga warna dinamis bait
            // bawah supaya dua bait berbeda warna (mock).
            final int bright = withAlpha(lerpColor(
                    lighten(col1, 0.45f), lighten(col2, 0.45f),
                    s.swapF), s.alphaF);
            final int dim = withAlpha(lerpColor(
                    lighten(col2, 0.15f), lighten(col1, 0.15f),
                    s.swapF), 0.68f * s.alphaF);
            if (!backingOnly && s.line != null
                    && s.mainWords != null
                    && !s.mainWords.isEmpty() && s.offs != null) {
                drawSweep(canvas, s.layout, s.mainWords,
                        s.offs, 0,
                        () -> {
                            s.paint.setShader(null);
                            s.paint.setColor(dim);
                        },
                        () -> {
                            s.paint.setShader(null);
                            s.paint.setColor(bright);
                        });
            } else if (!backingOnly) {
                // Bait per bait: sebaris utuh terang selama
                // aktif, redup di luar span-nya.
                s.paint.setShader(null);
                s.paint.setColor(active ? bright : dim);
                s.layout.draw(canvas);
            }
            s.paint.setShader(null);

            int y = backingOnly ? 0 : s.layout.getHeight();
            // v1.6.9: romanisasi di bawah preview, kata
            // per kata, keluarga warna mengikuti baitnya.
            if (!backingOnly && s.romLayout != null) {
                y += dp(2);
                final int romDim = withAlpha(lerpColor(
                        lighten(col2, 0.35f),
                        lighten(col1, 0.35f), s.swapF),
                        0.78f * s.alphaF);
                final int romBright = withAlpha(lerpColor(
                        lighten(col2, 0.55f),
                        lighten(col1, 0.55f), s.swapF),
                        0.98f * s.alphaF);
                int cs = canvas.save();
                canvas.translate(0, y);
                if (s.line != null && s.romWords != null
                        && !s.romWords.isEmpty()
                        && s.romOffs != null) {
                    drawSweep(canvas, s.romLayout, s.romWords,
                            s.romOffs, 0,
                            () -> s.romPaint.setColor(romDim),
                            () -> s.romPaint.setColor(romBright));
                } else {
                    s.romPaint.setColor(withAlpha(lerpColor(
                            lighten(col2, active ? 0.55f : 0.35f),
                            lighten(col1, active ? 0.55f : 0.35f),
                            s.swapF),
                            (active ? 0.98f : 0.55f)
                                    * s.alphaF));
                    s.romLayout.draw(canvas);
                }
                canvas.restoreToCount(cs);
                s.romPaint.clearShadowLayer();
                y += s.romLayout.getHeight();
            }

            // Backing vocal kecil di bawah, kata per kata
            // (v1.6.9), hanya mode satu bait; kelihatan saat
            // baris/backing berjalan.
            if (s.line != null && s.line.hasBacking()
                    && s.backingLayout != null) {
                boolean bActive = backingActiveAt(s, posMs);
                // v1.8.2 (Denny video): backing muncul/
                // hilang halus seperti halaman lirik
                // (ease+naik+fade), bukan pop-in boolean.
                // Ruang blockH sudah dicadangkan jadi blok
                // tidak lompat.
                long nowMs = SystemClock.elapsedRealtime();
                float dt = s.backingFrameAt == 0 ? 16f
                        : Math.min(100f,
                                nowMs - s.backingFrameAt);
                s.backingFrameAt = nowMs;
                float bTarget = bActive ? 1f : 0f;
                if (reduceSlotAnim || snapNextDraw) {
                    s.backingF = bTarget;
                    s.backingVel = 0f;
                } else if (s.interludeRise || interlude) {
                    s.backingF += (bTarget - s.backingF)
                            * (1f - (float) Math.exp(-dt / 140f));
                    if (Math.abs(bTarget - s.backingF) < 0.01f)
                        s.backingF = bTarget;
                    s.backingVel = 0f;
                } else {
                    // Backing naik 7dp mengikuti backingF:
                    // pegas yang sama supaya awal naiknya
                    // tidak menyentak.
                    float[] bf = spring(s.backingF,
                            s.backingVel, bTarget,
                            Math.min(dt, 34f), 12f, 0.005f);
                    s.backingF = Math.max(0f,
                            Math.min(1f, bf[0]));
                    s.backingVel = bf[1];
                }
                if (s.backingF != bTarget
                        || s.backingVel != 0f) needFrame = true;
                if (s.backingF > 0.01f) {
                    if (!backingOnly) y += dp(s.backingGapDp);
                    boolean bSweep = s.backingWordsEff != null
                            && !s.backingWordsEff.isEmpty()
                            && s.backingOffs != null;
                    s.backingPaint.clearShadowLayer();
                    int cs = canvas.save();
                    canvas.translate(0,
                            y + (1f - s.backingF) * dp(7));
                    if (bSweep) {
                        drawSweep(canvas, s.backingLayout,
                                s.backingWordsEff,
                                s.backingOffs, 1,
                                () -> s.backingPaint.setColor(
                                        withAlpha(
                                                lighten(col2,
                                                        0.45f),
                                                0.58f * s.backingF
                                                        * s.alphaF)),
                                () -> s.backingPaint.setColor(
                                        withAlpha(
                                                lighten(col2,
                                                        0.60f),
                                                0.85f * s.backingF
                                                        * s.alphaF)));
                    } else {
                        s.backingPaint.setColor(withAlpha(
                                lighten(col2, 0.45f),
                                0.85f * s.backingF * s.alphaF));
                        s.backingLayout.draw(canvas);
                    }
                    canvas.restoreToCount(cs);
                    s.backingPaint.clearShadowLayer();
                    y += s.backingLayout.getHeight();
                    // Romanisasi backing vocal di bawahnya,
                    // kata per kata, bila muat di ruang
                    // tetap.
                    if (s.backingRomLayout != null) {
                        y += dp(2);
                        boolean brSweep =
                                s.backingRomWords != null
                                        && !s.backingRomWords
                                                .isEmpty()
                                        && s.backingRomOffs
                                                != null;
                        s.backingRomPaint.clearShadowLayer();
                        int cs2 = canvas.save();
                        canvas.translate(0, y
                                + (1f - s.backingF) * dp(7));
                        if (brSweep) {
                            drawSweep(canvas,
                                    s.backingRomLayout,
                                    s.backingRomWords,
                                    s.backingRomOffs, 0,
                                    () -> s.backingRomPaint
                                            .setColor(withAlpha(
                                                    lighten(col2,
                                                            0.35f),
                                                    0.55f
                                                            * s.backingF
                                                            * s.alphaF)),
                                    () -> s.backingRomPaint
                                            .setColor(withAlpha(
                                                    lighten(col2,
                                                            0.60f),
                                                    0.85f
                                                            * s.backingF
                                                            * s.alphaF)));
                        } else {
                            s.backingRomPaint.setColor(
                                    withAlpha(
                                            lighten(col2, 0.35f),
                                            0.75f * s.backingF
                                                    * s.alphaF));
                            s.backingRomLayout.draw(canvas);
                        }
                        canvas.restoreToCount(cs2);
                    }
                }
            }
            canvas.restoreToCount(save);
            return needFrame;
        }

        /**
         * Sweep kata per kata melintasi maks 2 baris layout
         * mana pun (utama/romanisasi/backing). shift = awalan
         * non-kata di teks layout (mis. "(" backing).
         * Paint pemanggil sudah diset terang.
         */
        private void drawSweep(Canvas canvas, StaticLayout lay,
                               List<LyricsEngine.Word> words,
                               int[] wOffs, int shift,
                               Runnable setDim, Runnable setBright) {
            // Cari kata berjalan; sebelum kata pertama semua
            // redup, sesudah kata terakhir semua terang.
            int cur = -1;
            float sweepX = 0f;
            int ln = 0;
            int bestStart = Integer.MIN_VALUE;
            for (int i = 0; i < words.size(); i++) {
                LyricsEngine.Word w = words.get(i);
                int wEnd = w.endMs > w.startMs ? w.endMs
                        : i + 1 < words.size()
                                ? words.get(i + 1).startMs
                                : w.startMs + 400;
                if (posMs >= wEnd) continue;
                // Kata tumpang tindih: kata yang paling baru
                // mulai menang, tidak tertahan sustained lama.
                boolean started = posMs >= w.startMs;
                if (cur >= 0 && started
                        && w.startMs < bestStart) continue;
                if (cur >= 0 && !started
                        && bestStart != Integer.MIN_VALUE
                        && bestStart <= posMs) continue;
                cur = i;
                bestStart = w.startMs;
                int at = Math.min(wOffs[i * 2] + shift,
                        lay.getText().length());
                int endOff = Math.min(wOffs[i * 2 + 1] + shift,
                        lay.getText().length());
                int ln0 = lay.getLineForOffset(at);
                int ln1 = lay.getLineForOffset(
                        Math.max(at, endOff - 1));
                float x0 = lay.getPrimaryHorizontal(at);
                float frac = posMs <= w.startMs ? 0f
                        : Math.min(1f, (posMs - w.startMs)
                                / (float) Math.max(1, wEnd - w.startMs));
                ln = ln0;
                if (ln1 == ln0 + 1) {
                    // Kata terpotong wrap dua baris visual
                    // (After School: game\uBCF4 / \uB2E4):
                    // getPrimaryHorizontal(lineEnd) adalah
                    // awal baris bawah, sehingga interpolasi
                    // lama bergerak mundur. Petakan timing
                    // kata asli yang sama ke dua segmen
                    // visual menurut lebarnya: selesaikan
                    // baris atas, lalu lanjut baris bawah.
                    boolean rtlW =
                            lay.getParagraphDirection(ln0) < 0;
                    int breakOff = lay.getLineEnd(ln0);
                    float xUpperEnd = rtlW
                            ? lay.getLineLeft(ln0)
                            : lay.getLineRight(ln0);
                    float xLowerStart =
                            lay.getPrimaryHorizontal(breakOff);
                    float xEnd =
                            lay.getPrimaryHorizontal(endOff);
                    float seg1 = xUpperEnd - x0;
                    float seg2 = xEnd - xLowerStart;
                    float total = Math.abs(seg1)
                            + Math.abs(seg2);
                    float split = total > 0
                            ? Math.abs(seg1) / total : 1f;
                    if (frac <= split) {
                        sweepX = x0 + seg1 * (split == 0
                                ? 1f : frac / split);
                    } else {
                        ln = ln1;
                        sweepX = xLowerStart + seg2
                                * ((frac - split)
                                        / Math.max(0.0001f,
                                                1f - split));
                    }
                } else {
                    int endAt = Math.min(endOff,
                            lay.getLineEnd(ln0));
                    float x1 = ln1 > ln0
                            ? (lay.getParagraphDirection(ln0) < 0
                                    ? lay.getLineLeft(ln0)
                                    : lay.getLineRight(ln0))
                            : lay.getPrimaryHorizontal(endAt);
                    sweepX = x0 + (x1 - x0) * frac;
                }
                if (!started) break;
            }
            if (cur < 0) { // semua selesai: terang satu lapis
                setBright.run();
                lay.draw(canvas);
                return;
            }
            float top = lay.getLineTop(ln); // persis batas baris: tidak gambar ulang baris tetangga
            float bottom = lay.getLineBottom(ln);
            float base = lay.getLineBaseline(ln);
            float skew = -0.14f; // sama paint preview
            float xTop = sweepX + skew * (top - base);
            float xBot = sweepX + skew * (bottom - base);
            float left = -dp(16), right = getWidth() + dp(16);
            boolean rtl = lay.getParagraphDirection(ln) < 0;
            Path bright = new Path();
            Path dim = new Path();
            if (!rtl) {
                bright.addRect(left, -dp(16), right, top,
                        Path.Direction.CW);
                bright.moveTo(left, top);
                bright.lineTo(xTop, top);
                bright.lineTo(xBot, bottom);
                bright.lineTo(left, bottom);
                bright.close();
                dim.moveTo(xTop, top);
                dim.lineTo(right, top);
                dim.lineTo(right, bottom);
                dim.lineTo(xBot, bottom);
                dim.close();
                dim.addRect(left, bottom, right,
                        lay.getHeight() + dp(16), Path.Direction.CW);
            } else {
                // Arab/RTL: terang dari kanan (sapuan4 L2).
                bright.addRect(left, -dp(16), right, top,
                        Path.Direction.CW);
                bright.moveTo(xTop, top);
                bright.lineTo(right, top);
                bright.lineTo(right, bottom);
                bright.lineTo(xBot, bottom);
                bright.close();
                dim.moveTo(left, top);
                dim.lineTo(xTop, top);
                dim.lineTo(xBot, bottom);
                dim.lineTo(left, bottom);
                dim.close();
                dim.addRect(left, bottom, right,
                        lay.getHeight() + dp(16), Path.Direction.CW);
            }
            // Dua wilayah lepas: tiap piksel huruf digambar
            // tepat sekali, tidak ada lapisan ganda berkabut.
            int cs = canvas.save();
            canvas.clipPath(dim);
            setDim.run();
            lay.draw(canvas);
            canvas.restoreToCount(cs);
            cs = canvas.save();
            canvas.clipPath(bright);
            setBright.run();
            lay.draw(canvas);
            canvas.restoreToCount(cs);
        }
    }

    class LyricLineView extends View {
        final LyricsEngine.Line line;
        private final TextPaint mainPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint backingPaint =
                new TextPaint(Paint.ANTI_ALIAS_FLAG);
        // v1.6.3-beta: romanisasi kecil/redup di bawah baris
        // asli (dan di bawah backing vocal), hanya untuk
        // baris non-Latin; sweep kata-per-kata memakai
        // timing kata asli yang sama.
        private final TextPaint romPaint =
                new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint backingRomPaint =
                new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private String romText, backingRomText;
        private List<LyricsEngine.Word> romWords, backingRomWords;
        private final Paint maskPaint = new Paint();
        private StaticLayout mainLayout, backingLayout;
        private StaticLayout romLayout, backingRomLayout;
        private int layoutWidth = -1;
        private int[] wordOffsets, backingOffsets;
        private int[] romOffsets, backingRomOffsets;
        // Eased state, driven per frame from lyricFrame().
        float activeF = 0f;      // 0 inactive .. 1 active
        private float lastBackingLayoutF = 0f;
        float whiteF = 0f;       // white sweep layer opacity
        float backingF = 0f;     // backing line shown fraction
        float romF = 0f;         // v1.6.5 romanisasi shown fraction
        private float lastRomLayoutF = 0f;
        float windowF = 1f;      // 5-line window visibility
        int posMs = 0;
        boolean past = false;

        LyricLineView(LyricsEngine.Line line) {
            super(PlayerActivity.this);
            this.line = line;
            float sp = getResources().getDisplayMetrics().scaledDensity;
            // Font lirik terpilih (pref "lyric_font") HANYA di
            // halaman lirik ini: baris utama + backing +
            // romanisasi. Preview pemutar tidak berubah.
            mainPaint.setTypeface(lyricTypeface(800));
            // v1.3.0 (Denny): smaller, words were clipped.
            // v1.5.7: ukuran lirik dari Pengaturan.
            float lscale = lyricSizeScale();
            mainPaint.setTextSize(26f * lscale * sp);
            backingPaint.setTypeface(lyricTypeface(700));
            backingPaint.setTextSize(15f * lscale * sp);
            romPaint.setTypeface(lyricTypeface(400));
            romPaint.setTextSize(15.5f * lscale * sp);
            backingRomPaint.setTypeface(lyricTypeface(400));
            backingRomPaint.setTextSize(12.5f * lscale * sp);
            Rom rom = buildRom(line.text, line.words);
            romText = rom == null ? null : rom.text;
            romWords = rom == null ? null : rom.words;
            Rom brom = line.hasBacking()
                    ? buildRom(line.backingText, line.backingWords)
                    : null;
            backingRomText = brom == null ? null : brom.text;
            backingRomWords = brom == null ? null : brom.words;
            setContentDescription(line.text
                    + (romText != null ? ". Romanisasi: " + romText : "")
                    + (line.hasBacking()
                            ? ". Backing: " + line.backingText : "")
                    + ". Ketuk untuk lompat ke baris ini");
            setOnClickListener(v -> {
                if (windowF > 0.5f) seekToMs(Math.max(0, line.startMs - lyricOffsetMs)); // v1.8.0
            });
        }

        /** Font lirik berubah di Pengaturan: ganti typeface
         *  semua paint baris ini dan buang layout lama supaya
         *  lebar/tinggi diukur ulang dengan font baru. */
        /** Romanisasi/ukuran berubah: bangun ulang baris
         *  romanisasi + ukuran paint lagu terbuka ini. */
        void applyLyricPrefs() {
            float sp = getResources().getDisplayMetrics().scaledDensity;
            float lscale = lyricSizeScale();
            mainPaint.setTextSize(26f * lscale * sp);
            backingPaint.setTextSize(15f * lscale * sp);
            romPaint.setTextSize(15.5f * lscale * sp);
            backingRomPaint.setTextSize(12.5f * lscale * sp);
            Rom rom = buildRom(line.text, line.words);
            romText = rom == null ? null : rom.text;
            romWords = rom == null ? null : rom.words;
            Rom brom = line.hasBacking()
                    ? buildRom(line.backingText, line.backingWords)
                    : null;
            backingRomText = brom == null ? null : brom.text;
            backingRomWords = brom == null ? null : brom.words;
            if (romText == null) {
                romF = 0f;
                lastRomLayoutF = 0f;
            }
            mainLayout = null;
            backingLayout = null;
            romLayout = null;
            backingRomLayout = null;
            layoutWidth = -1;
            requestLayout();
            invalidate();
        }

        void applyLyricFont() {
            mainPaint.setTypeface(lyricTypeface(800));
            backingPaint.setTypeface(lyricTypeface(700));
            romPaint.setTypeface(lyricTypeface(400));
            backingRomPaint.setTypeface(lyricTypeface(400));
            mainLayout = null;
            backingLayout = null;
            romLayout = null;
            backingRomLayout = null;
            layoutWidth = -1;
            requestLayout();
            invalidate();
        }

        private class Rom {
            String text;
            List<LyricsEngine.Word> words; // timing sama dgn kata asli
        }

        /**
         * Romanisasi per kata timed (sweep sinkron persis),
         * atau per baris utuh bila tidak ada timing kata /
         * kata timed tidak mencakup teks non-Latinnya.
         * Null = tidak perlu baris romanisasi (Latin biasa
         * atau murni kanji/Hanzi tanpa kamus).
         */
        private Rom buildRom(String text,
                                    List<LyricsEngine.Word> words) {
            if (text == null || text.trim().isEmpty()
                    || !Romanizer.needsRomanization(text)) {
                return null;
            }
            if (words != null && !words.isEmpty()) {
                StringBuilder orig = new StringBuilder();
                StringBuilder rom = new StringBuilder();
                List<LyricsEngine.Word> romWords = new ArrayList<>();
                for (LyricsEngine.Word w : words) {
                    String r = Romanizer.romanize(w.text);
                    if (r == null || r.trim().isEmpty()) r = w.text;
                    if (orig.length() > 0) {
                        orig.append(' ');
                        rom.append(' ');
                    }
                    orig.append(w.text);
                    rom.append(r);
                    romWords.add(new LyricsEngine.Word(
                            w.startMs, w.endMs, r));
                }
                if (Romanizer.shouldShow(text, rom.toString())) {
                    Rom out = new Rom();
                    out.text = rom.toString();
                    out.words = romWords;
                    return out;
                }
            }
            String r = Romanizer.romanize(text);
            if (!Romanizer.shouldShow(text, r)) return null;
            Rom out = new Rom();
            out.text = r;
            out.words = null; // sweep per durasi baris
            return out;
        }

        private StaticLayout makeLayout(String text, TextPaint paint,
                                        int width) {
            Layout.Alignment align = line.singer == 2
                    ? Layout.Alignment.ALIGN_OPPOSITE
                    : Layout.Alignment.ALIGN_NORMAL;
            return StaticLayout.Builder
                    .obtain(text, 0, text.length(), paint, Math.max(1, width))
                    .setAlignment(align)
                    .setLineSpacing(0f, 1.22f)
                    .setIncludePad(true)
                    .build();
        }

        private int[] offsets(String text, List<LyricsEngine.Word> words) {
            if (words == null || words.isEmpty()) return null;
            int[] out = new int[words.size() * 2];
            int cursor = 0;
            for (int i = 0; i < words.size(); i++) {
                String w = words.get(i).text;
                int at = text.indexOf(w, cursor);
                if (at < 0) at = text.indexOf(w);
                if (at < 0) at = Math.min(cursor, text.length());
                out[i * 2] = at;
                out[i * 2 + 1] = Math.min(text.length(), at + w.length());
                cursor = out[i * 2 + 1];
            }
            return out;
        }

        // Horizontal bleed inside the view (view itself is
        // widened by negative margins in renderLyrics): text
        // never touches the view edge, so shadow-blur and
        // active scale are not clipped flat at the first/
        // last letter. Text position on screen unchanged.
        private int bleed() { return dp(14); } // v1.6.3-beta

        private void ensureLayouts(int width) {
            int textWidth = Math.max(1, width - bleed() * 2);
            if (textWidth == layoutWidth && mainLayout != null) return;
            layoutWidth = textWidth;
            width = textWidth;
            mainLayout = makeLayout(line.text, mainPaint, width);
            wordOffsets = offsets(line.text, line.words);
            // v1.6.5 (Denny foto NEON): ujung romanisasi
            // kepotong -- baris romanisasi lebih panjang dari
            // aslinya sampai menyentuh tepi, lalu skala aktif
            // 1,03 + feather sweep mendorong ujungnya keluar
            // clip viewport. Layout romanisasi dipersempit
            // 16dp supaya ujungnya selalu di dalam layar.
            int romWidth = Math.max(1, width - dp(16));
            romLayout = romText == null ? null
                    : makeLayout(romText, romPaint, romWidth);
            romOffsets = romText == null ? null
                    : offsets(romText, romWords);
            if (line.hasBacking()) {
                backingLayout = makeLayout(line.backingText,
                        backingPaint, width);
                backingOffsets = offsets(line.backingText,
                        line.backingWords);
                backingRomLayout = backingRomText == null ? null
                        : makeLayout(backingRomText,
                                backingRomPaint, romWidth);
                backingRomOffsets = backingRomText == null ? null
                        : offsets(backingRomText, backingRomWords);
            } else {
                backingLayout = null;
                backingOffsets = null;
                backingRomLayout = null;
                backingRomOffsets = null;
            }
        }

        private int romHeight() {
            return romLayout == null ? 0
                    : romLayout.getHeight() + dp(3);
        }

        private int backingHeight() {
            if (backingLayout == null) return 0;
            int h = backingLayout.getHeight() + dp(5);
            if (backingRomLayout != null) {
                h += backingRomLayout.getHeight() + dp(2);
            }
            return h;
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            if (width <= 0) {
                width = getResources().getDisplayMetrics().widthPixels
                        - dp(56);
            }
            ensureLayouts(width);
            // v1.3.0: roomy gap between lyric lines; backing
            // vocal stays tight under its main line.
            int h = dp(14) + mainLayout.getHeight()
                    + Math.round(romHeight() * romF)
                    + Math.round(backingHeight() * backingF) + dp(14);
            setMeasuredDimension(width, h);
        }

        /** Ease toward targets; returns true when still moving. */
        /** Sorotan mati seketika (baris di luar jendela). */
        void clearHighlight() {
            boolean fold = romF != 0f || backingF != 0f;
            if (activeF == 0f && whiteF == 0f && !fold) return;
            activeF = 0f;
            whiteF = 0f;
            if (fold) {
                romF = 0f;
                backingF = 0f;
                lastRomLayoutF = 0f;
                lastBackingLayoutF = 0f;
                requestLayout();
            }
            setScaleX(1f);
            setScaleY(1f);
            invalidate();
        }

        /** Romanisasi seketika (panel baru dibuka/dirender). */
        void setRomInstant(float f) {
            if (romF == f) return;
            romF = f;
            lastRomLayoutF = f;
            requestLayout();
            invalidate();
        }

        boolean ease(float activeTarget, float whiteTarget,
                     float backingTarget, float romTarget,
                     int pos, boolean isPast,
                     float easeF, float backingEaseF,
                     float windowTarget, float windowEaseF) {
            posMs = pos;
            past = isPast;
            boolean moving = false;
            float[] cur = {activeF, whiteF, backingF, windowF,
                    romF};
            float[] tgt = {activeTarget, whiteTarget,
                    backingTarget, windowTarget, romTarget};
            float[] fac = {easeF, easeF, backingEaseF,
                    windowEaseF, backingEaseF};
            for (int i = 0; i < 5; i++) {
                float d = tgt[i] - cur[i];
                if (Math.abs(d) > 0.004f) {
                    cur[i] += d * fac[i];
                    moving = true;
                } else {
                    cur[i] = tgt[i];
                }
            }
            activeF = cur[0];
            whiteF = cur[1];
            backingF = cur[2];
            windowF = cur[3];
            romF = cur[4];
            if (Math.abs(getAlpha() - windowF) > 0.004f) {
                setAlpha(windowF);
            }
            float scale = 1f + 0.03f * activeF;
            // Pivot on the text edge (inside the bleed), so
            // scaling grows inward, never past the view edge.
            setPivotX(line.singer == 2
                    ? getWidth() - bleed() : bleed());
            // v1.6.6 (Denny video geter): pivotY lama =
            // getHeight()/2, ikut berubah tiap tinggi fold
            // romanisasi/backing berubah, jadi baris aktif
            // yang terskala bergeser naik-turun bergetar.
            // Pivot dipaku di tengah baris utama.
            setPivotY(dp(14) + (mainLayout == null ? dp(16)
                    : mainLayout.getHeight() / 2f));
            if (Math.abs(getScaleX() - scale) > 0.0005f) {
                setScaleX(scale);
                setScaleY(scale);
            }
            // Backing fold changes measured height; relayout
            // of the whole lyrics list per frame was a lag
            // source. Only relayout on >=3dp height steps
            // (and on landing exactly on the target).
            // v1.6.6 geter: langkah fold 3dp membuat baris di
            // bawahnya melompat ~8px tiap langkah dan kompensasi
            // paku fokus telat satu frame. Langkah 1px: gerak
            // fold mulus, tidak bergetar.
            if (backingLayout != null
                    && (Math.abs(backingHeight()
                            * (backingF - lastBackingLayoutF)) >= 1
                        || backingF == backingTarget
                                && lastBackingLayoutF != backingTarget)) {
                lastBackingLayoutF = backingF;
                requestLayout();
            }
            if (romLayout != null
                    && (Math.abs(romHeight()
                            * (romF - lastRomLayoutF)) >= 1
                        || romF == romTarget
                                && lastRomLayoutF != romTarget)) {
                lastRomLayoutF = romF;
                requestLayout();
            }
            if (moving || activeF > 0.01f) invalidate();
            return moving;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (mainLayout == null) ensureLayouts(getWidth());
            if (mainLayout == null) return;
            canvas.save();
            canvas.translate(bleed(), dp(14));
            // Dim base, softly blurred while inactive (shadow of
            // the same colour = cheap blur, no layer repaint).
            float blur = 0f; // v1.8.7 tanpa shadow-blur, cahaya hanya huruf
            int dimAlpha = Math.round(255f
                    * (past ? 0.62f : 0.58f + 0.20f * activeF));
            mainPaint.setColor(Color.argb(dimAlpha, 255, 255, 255));
            if (blur > 0.4f) {
                mainPaint.setShadowLayer(blur, 0, 0,
                        Color.argb(Math.round(dimAlpha * 0.55f),
                                255, 255, 255));
            } else {
                mainPaint.clearShadowLayer();
            }
            mainLayout.draw(canvas);
            mainPaint.clearShadowLayer();
            // White sweep layer with feathered leading edge.
            if (whiteF > 0.01f) {
                drawSweep(canvas, mainLayout, mainPaint, line.words,
                        wordOffsets, line.startMs, line.mainEndMs(),
                        whiteF);
            }
            canvas.restore();
            // Romanisasi: kecil/redup tepat di bawah baris
            // asli, sweep mengikuti timing kata yang sama.
            if (romLayout != null && romF > 0.01f) {
                canvas.save();
                canvas.translate(bleed()
                                + (line.singer == 2 ? dp(8) : 0),
                        dp(14) + mainLayout.getHeight() + dp(3)
                                + (1f - romF) * dp(7));
                int rAlpha = Math.round(255f * romF
                        * (past ? 0.68f : 0.62f + 0.20f * activeF));
                romPaint.setColor(Color.argb(rAlpha, 255, 255, 255));
                romPaint.clearShadowLayer();
                romLayout.draw(canvas);
                if (whiteF > 0.01f) {
                    drawSweep(canvas, romLayout, romPaint, romWords,
                            romOffsets, line.startMs, line.mainEndMs(),
                            whiteF * 0.92f * romF);
                }
                canvas.restore();
            }
            // Backing vocal: small line under the main line,
            // rising + fading in, folding away when done.
            if (backingLayout != null && backingF > 0.01f) {
                canvas.save();
                canvas.translate(bleed(), dp(14) + mainLayout.getHeight()
                        + Math.round(romHeight() * romF)
                        + dp(5) + (1f - backingF) * dp(7));
                int bAlpha = Math.round(255f * 0.82f * backingF);
                backingPaint.setColor(Color.argb(bAlpha, 255, 255, 255));
                backingPaint.clearShadowLayer();
                backingLayout.draw(canvas);
                drawSweep(canvas, backingLayout, backingPaint,
                        line.backingWords, backingOffsets,
                        line.backingStartMs, backingEndEff(line),
                        backingF);
                // Romanisasi backing vocal, di bawah backing-nya.
                if (backingRomLayout != null) {
                    canvas.save();
                    canvas.translate(line.singer == 2 ? dp(8) : 0,
                            backingLayout.getHeight() + dp(2));
                    int brAlpha = Math.round(255f * 0.72f * backingF);
                    backingRomPaint.setColor(
                            Color.argb(brAlpha, 255, 255, 255));
                    backingRomPaint.clearShadowLayer();
                    backingRomLayout.draw(canvas);
                    drawSweep(canvas, backingRomLayout,
                            backingRomPaint, backingRomWords,
                            backingRomOffsets, line.backingStartMs,
                            line.backingEndMs, backingF * 0.9f);
                    canvas.restore();
                }
                canvas.restore();
            }
        }

        private LyricsEngine.Word curWord;
        private float curWordX0, curWordX1;
        private int curWordRow;
        /**
         * Draw the layout in solid white, masked so only the sung
         * part shows: earlier wrapped rows fully, the current row
         * up to the sweep x with a feathered gradient edge, later
         * rows not at all. Sweep x follows word timings inside
         * each word (left to right across the letters), or the
         * whole line duration when there are no word timings.
         */
        private void drawSweep(Canvas canvas, StaticLayout layout,
                               TextPaint paint,
                               List<LyricsEngine.Word> words,
                               int[] offs, int startMs, int endMs,
                               float alphaF) {
            // Find sweep row + x.
            int rows = layout.getLineCount();
            int sweepRow = rows - 1;
            float sweepX = layout.getWidth();
            boolean done = false;
            if (words != null && offs != null && !words.isEmpty()) {
                done = true;
                int bestStart = Integer.MIN_VALUE;
                for (int i = 0; i < words.size(); i++) {
                    LyricsEngine.Word w = words.get(i);
                    int wEnd = w.endMs > w.startMs ? w.endMs
                            : i + 1 < words.size()
                                    ? words.get(i + 1).startMs
                                    : Math.max(endMs, w.startMs + 400);
                    if (posMs < wEnd) {
                        // Tumpang tindih: kata terbaru yang
                        // mulai menang (sapuan7 B4).
                        boolean started = posMs >= w.startMs;
                        if (!done && started
                                && w.startMs < bestStart) continue;
                        if (!done && !started
                                && bestStart <= posMs) continue;
                        done = false;
                        bestStart = w.startMs;
                        int off = offs[i * 2];
                        int offEnd = offs[i * 2 + 1];
                        sweepRow = layout.getLineForOffset(off);
                        float x0 = layout.getPrimaryHorizontal(off);
                        float x1 = layout.getPrimaryHorizontal(offEnd);
                        if (layout.getLineForOffset(
                                Math.max(off, offEnd - 1)) != sweepRow) {
                            x1 = layout.getLineRight(sweepRow);
                        }
                        float frac = posMs <= w.startMs ? 0f
                                : Math.min(1f, (posMs - w.startMs)
                                        / (float) Math.max(1, wEnd - w.startMs));
                        // v1.7.9: suku kata karangan v1.7.8
                        // (tebakan vokal + smoothstep) membuat
                        // sweep berhenti-berdenyut di batas
                        // suku kata = sinkron terasa rusak.
                        // ReChord memakai timing suku kata ASLI
                        // dari TTML; tanpa data itu sweep kata
                        // linear seperti sebelum v1.7.8 yang
                        // sudah terbukti di HP Denny.
                        sweepX = x0 + (x1 - x0) * frac;
                        curWord = w; curWordX0 = x0; curWordX1 = x1;
                        curWordRow = sweepRow;
                        if (posMs < w.startMs) break;
                    }
                }
            } else {
                // Bait per bait: sebaris utuh menyala, tidak
                // disapu kata perkata menurut durasi baris.
                done = true;
            }
            paint.setColor(Color.argb(
                    Math.round(255f * Math.min(1f, alphaF)), 255, 255, 255));
            float feather = dp(2); // v1.8.8 mask rapat, cahaya hanya huruf
            if (done) {
                layout.draw(canvas);
                return;
            }
            // v1.6.3-beta (Denny "Make" kepotong kiri, "more"
            // kepotong atas): clip sweep lama persis batas
            // layout/baris, jadi overhang glyph (bearing kiri
            // huruf awal, ascender baris pertama, descender
            // baris terakhir) dipotong rata di layer putih.
            // Clip diperlebar ke segala sisi; batas antar
            // baris wrap tetap persis supaya baris berikutnya
            // tidak ikut menyala.
            int padX = dp(12);
            for (int r = 0; r < rows; r++) {
                if (r > sweepRow) break;
                int top = layout.getLineTop(r);
                int bottom = layout.getLineBottom(r);
                int clipTop = top - (r == 0 ? dp(10) : 0);
                int clipBottom = bottom
                        + (r == rows - 1 ? dp(10) : 0);
                if (r < sweepRow) {
                    // Fully sung row: plain clipped draw, no
                    // offscreen saveLayer per row per frame.
                    int save0 = canvas.save();
                    canvas.clipRect(-padX, clipTop,
                            layout.getWidth() + padX, clipBottom);
                    layout.draw(canvas);
                    canvas.restoreToCount(save0);
                    continue;
                }
                int save = canvas.saveLayer(-padX, clipTop,
                        layout.getWidth() + padX, clipBottom, null);
                canvas.clipRect(-padX, clipTop,
                        layout.getWidth() + padX, clipBottom);
                layout.draw(canvas);
                if (r == sweepRow) {
                    boolean rtl = layout
                            .getParagraphDirection(r) < 0;
                    LinearGradient grad = rtl
                            ? new LinearGradient(
                                    sweepX + feather, 0,
                                    sweepX - feather * 0.35f, 0,
                                    new int[]{0xFFFFFFFF,
                                            0xFFFFFFFF, 0x00FFFFFF},
                                    new float[]{0f, 0.72f, 1f},
                                    Shader.TileMode.CLAMP)
                            : new LinearGradient(
                                    sweepX - feather, 0,
                                    sweepX + feather * 0.35f, 0,
                                    new int[]{0xFFFFFFFF,
                                            0xFFFFFFFF, 0x00FFFFFF},
                                    new float[]{0f, 0.72f, 1f},
                                    Shader.TileMode.CLAMP);
                    maskPaint.setShader(grad);
                    maskPaint.setXfermode(new PorterDuffXfermode(
                            PorterDuff.Mode.DST_IN));
                    canvas.drawRect(-padX, clipTop,
                            layout.getWidth() + padX, clipBottom,
                            maskPaint);
                    maskPaint.setShader(null);
                    maskPaint.setXfermode(null);
                }
                canvas.restoreToCount(save);
            }
            // v1.8.2 (Denny video Velvet berbayang): overlay
            // kata ditahan v1.7.8 menggambar kata SEKALI LAGI
            // diskala+glow di atas salinan dasar yang tidak
            // dihapus = dobel bergeser. Dibuang; sweep layout
            // yang sama saja, cahaya hanya di huruf.
            curWord = null;
        }
    }

    /** Three-dot interlude, inline between lyric lines. */
    class InterludeDotsView extends View {
        final int gapStartMs, gapEndMs;
        int lineIndex = 0;
        float showF = 0f;
        float lastLayoutF = 0f;
        private final Paint dotPaint =
                new Paint(Paint.ANTI_ALIAS_FLAG);
        float progress = 0f;

        InterludeDotsView(int gapStartMs, int gapEndMs) {
            super(PlayerActivity.this);
            this.gapStartMs = gapStartMs;
            this.gapEndMs = gapEndMs;
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            setMeasuredDimension(width,
                    Math.round(dp(36) * showF));
        }

        boolean ease(float target, float prog, float easeF) {
            progress = prog;
            float d = target - showF;
            if (Math.abs(d) > 0.004f) {
                showF += d * easeF;
                // Fold 1px seperti backing/romanisasi:
                // langkah 3dp lama menggeser seluruh blok
                // lirik patah-patah sebelum bait pertama.
                if (Math.abs(dp(36) * (showF - lastLayoutF))
                        >= 1) {
                    lastLayoutF = showF;
                    requestLayout();
                }
                invalidate();
                return true;
            }
            if (showF != target) {
                showF = target;
                lastLayoutF = target;
                requestLayout();
                invalidate();
            } else if (showF > 0.01f) {
                invalidate(); // dots keep lighting in turn
            }
            return false;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (showF <= 0.01f) return;
            Paint p = dotPaint;
            p.setStyle(Paint.Style.FILL);
            float cy = getHeight() / 2f + (1f - showF) * dp(6);
            for (int i = 0; i < 3; i++) {
                // Dots light up in turn across the gap.
                float fill = Math.max(0f, Math.min(1f,
                        progress * 3f - i));
                float alpha = (0.22f + 0.78f * fill) * showF;
                p.setColor(Color.argb(Math.round(255f * alpha),
                        255, 255, 255));
                // Sedikit lebih besar (Denny), tidak
                // berlebihan; tinggi baris tetap 36dp.
                float r = dp(6.5f) * (0.82f + 0.30f * fill);
                canvas.drawCircle(dp(9) + i * dp(23), cy, r, p);
            }
        }
    }

    // ---- hand-drawn icon view (paths ported from the WebView SVGs) ---------------

    static class IconView extends View {
        static final int LYRICS = 1, SHUFFLE = 2, REPEAT = 3, QUEUE = 4,
                STAR = 5, DOTS = 6, INFINITY = 7, SPEAKER_LO = 8,
                SPEAKER_HI = 9, PLAY = 10, PAUSE = 11, PREV = 12, NEXT = 13,
                PLAYLIST_ADD = 14, RADIO = 15, SHARE = 16, ARTIST = 17,
                ALBUM = 18, HEART = 19, PHONE = 20, CAST = 21, WAVE_EQ = 22,
                DOWNLOAD = 23, MOON = 24;

        private int type;
        private int color = Color.WHITE;
        private boolean filled = false;
        private float strokeUnits = 2.05f;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);

        IconView(android.content.Context ctx, int type) {
            super(ctx);
            this.type = type;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            stroke.setDither(true);
            fill.setDither(true);
            fill.setStyle(Paint.Style.FILL);
        }

        void setType(int t) { type = t; invalidate(); }
        void setIconColor(int c) { color = c; invalidate(); }
        void setFilled(boolean f) { filled = f; invalidate(); }
        void setStrokeWidthUnits(float u) { strokeUnits = u; invalidate(); }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float vw = (type == PREV || type == NEXT) ? 56f : 24f;
            float vh = (type == PREV || type == NEXT) ? 36f : 24f;
            float scale = Math.min(getWidth() / vw, getHeight() / vh);
            canvas.save();
            canvas.translate((getWidth() - vw * scale) / 2f,
                    (getHeight() - vh * scale) / 2f);
            canvas.scale(scale, scale);
            stroke.setColor(color);
            stroke.setStrokeWidth(strokeUnits);
            fill.setColor(color);
            switch (type) {
                case LYRICS: drawLyrics(canvas); break;
                case SHUFFLE: drawShuffle(canvas); break;
                case REPEAT: drawRepeat(canvas); break;
                case QUEUE: drawQueue(canvas); break;
                case STAR: drawStar(canvas); break;
                case HEART: drawHeart(canvas); break;
                case DOTS:
                    canvas.drawCircle(5, 12, 1.7f, fill);
                    canvas.drawCircle(12, 12, 1.7f, fill);
                    canvas.drawCircle(19, 12, 1.7f, fill);
                    break;
                case INFINITY: {
                    Path p = new Path();
                    p.moveTo(7.5f, 15.5f);
                    p.cubicTo(5.5f, 15.5f, 4f, 13.9f, 4f, 12f);
                    p.cubicTo(4f, 10.1f, 5.5f, 8.5f, 7.5f, 8.5f);
                    p.cubicTo(11.5f, 8.5f, 12.5f, 15.5f, 16.5f, 15.5f);
                    p.cubicTo(18.5f, 15.5f, 20f, 13.9f, 20f, 12f);
                    p.cubicTo(20f, 10.1f, 18.5f, 8.5f, 16.5f, 8.5f);
                    p.cubicTo(12.5f, 8.5f, 11.5f, 15.5f, 7.5f, 15.5f);
                    p.close();
                    canvas.drawPath(p, stroke);
                    break;
                }
                case PHONE:
                    canvas.drawRoundRect(new RectF(7, 2.5f, 17, 21.5f),
                            2.2f, 2.2f, stroke);
                    canvas.drawLine(10.5f, 18.8f, 13.5f, 18.8f, stroke);
                    break;
                case CAST:
                    canvas.drawRoundRect(new RectF(3, 5, 21, 19),
                            2f, 2f, stroke);
                    canvas.drawArc(new RectF(4.5f, 12.5f, 11, 19),
                            -90, 90, false, stroke);
                    canvas.drawArc(new RectF(4.5f, 9.5f, 14, 19),
                            -90, 90, false, stroke);
                    canvas.drawCircle(6.2f, 17.2f, 1.1f, fill);
                    break;
                case DOWNLOAD: {
                    Path p = new Path();
                    p.moveTo(12, 3.5f); p.lineTo(12, 15);
                    p.moveTo(6.5f, 10); p.lineTo(12, 15.5f);
                    p.lineTo(17.5f, 10);
                    p.moveTo(4.5f, 17.5f); p.lineTo(4.5f, 20.5f);
                    p.lineTo(19.5f, 20.5f); p.lineTo(19.5f, 17.5f);
                    canvas.drawPath(p, stroke);
                    break;
                }
                case MOON: {
                    Path outer = new Path();
                    outer.addCircle(11.5f, 12.5f, 8.2f,
                            Path.Direction.CW);
                    Path cut = new Path();
                    cut.addCircle(16.2f, 8f, 6.9f,
                            Path.Direction.CW);
                    outer.op(cut, Path.Op.DIFFERENCE);
                    canvas.drawPath(outer, fill);
                    break;
                }
                case WAVE_EQ:
                    canvas.drawLine(4, 10, 4, 14, stroke);
                    canvas.drawLine(8, 6, 8, 18, stroke);
                    canvas.drawLine(12, 9, 12, 15, stroke);
                    canvas.drawLine(16, 4.5f, 16, 19.5f, stroke);
                    canvas.drawLine(20, 10.5f, 20, 13.5f, stroke);
                    break;
                case SPEAKER_LO: drawSpeaker(canvas, false); break;
                case SPEAKER_HI: drawSpeaker(canvas, true); break;
                case PLAY: {
                    Path p = new Path();
                    p.moveTo(7, 4.8f);
                    p.lineTo(7, 19.2f);
                    p.quadTo(7, 20.1f, 8.8f, 19.2f);
                    p.lineTo(20, 13);
                    p.quadTo(20.8f, 12.5f, 20, 11.9f);
                    p.lineTo(8.8f, 3.9f);
                    p.quadTo(7, 3.4f, 7, 4.8f);
                    p.close();
                    canvas.drawPath(p, fill);
                    break;
                }
                case PAUSE:
                    canvas.drawRoundRect(new RectF(6, 4.5f, 10.4f, 19.5f),
                            1.6f, 1.6f, fill);
                    canvas.drawRoundRect(new RectF(13.6f, 4.5f, 18, 19.5f),
                            1.6f, 1.6f, fill);
                    break;
                case PREV: drawDoubleTriangle(canvas, true); break;
                case NEXT: drawDoubleTriangle(canvas, false); break;
                case PLAYLIST_ADD: {
                    Path p = new Path();
                    p.moveTo(9, 18.5f);
                    p.lineTo(9, 6);
                    p.lineTo(19, 4);
                    p.lineTo(19, 15.5f);
                    canvas.drawPath(p, stroke);
                    canvas.drawCircle(6.5f, 18.5f, 2.5f, stroke);
                    canvas.drawCircle(16.5f, 15.5f, 2.5f, stroke);
                    break;
                }
                case RADIO: {
                    canvas.drawCircle(12, 12, 2.2f, stroke);
                    canvas.drawArc(new RectF(5.6f, 5.6f, 18.4f, 18.4f),
                            135, 90, false, stroke);
                    canvas.drawArc(new RectF(5.6f, 5.6f, 18.4f, 18.4f),
                            -45, 90, false, stroke);
                    canvas.drawArc(new RectF(2, 2, 22, 22),
                            135, 90, false, stroke);
                    canvas.drawArc(new RectF(2, 2, 22, 22),
                            -45, 90, false, stroke);
                    break;
                }
                case SHARE: {
                    Path p = new Path();
                    p.moveTo(12, 15);
                    p.lineTo(12, 4);
                    p.moveTo(8, 7.5f);
                    p.lineTo(12, 3.5f);
                    p.lineTo(16, 7.5f);
                    p.moveTo(5, 12.5f);
                    p.lineTo(5, 19.5f);
                    p.quadTo(5, 21, 6.5f, 21);
                    p.lineTo(17.5f, 21);
                    p.quadTo(19, 21, 19, 19.5f);
                    p.lineTo(19, 12.5f);
                    canvas.drawPath(p, stroke);
                    break;
                }
                case ARTIST: {
                    canvas.drawCircle(12, 8, 4, stroke);
                    canvas.drawArc(new RectF(4.5f, 13, 19.5f, 28),
                            180, 180, false, stroke);
                    break;
                }
                case ALBUM:
                    canvas.drawRoundRect(new RectF(3.5f, 3.5f, 20.5f, 20.5f),
                            3, 3, stroke);
                    canvas.drawCircle(12, 12, 3.4f, stroke);
                    break;
                default:
                    break;
            }
            canvas.restore();
        }

        private void drawLyrics(Canvas canvas) {
            // Tailed quote bubble.
            Path bubble = new Path();
            bubble.moveTo(6.6f, 4.4f);
            bubble.lineTo(18.4f, 4.4f);
            bubble.cubicTo(19.9f, 4.4f, 21, 5.6f, 21, 7.1f);
            bubble.lineTo(21, 14.7f);
            bubble.cubicTo(21, 16.2f, 19.9f, 17.4f, 18.4f, 17.4f);
            bubble.lineTo(9.6f, 17.4f);
            bubble.cubicTo(8.2f, 18.6f, 6.8f, 19.7f, 5.7f, 20.6f);
            bubble.cubicTo(5.0f, 21.2f, 4.0f, 20.5f, 4.0f, 19.8f);
            bubble.lineTo(4.0f, 7.1f);
            bubble.cubicTo(4.0f, 5.6f, 5.1f, 4.4f, 6.6f, 4.4f);
            bubble.close();
            canvas.drawPath(bubble, stroke);
            // Filled quote marks.
            for (float dx : new float[]{0f, 5.6f}) {
                Path q = new Path();
                q.moveTo(9.4f + dx, 8f);
                q.cubicTo(8.2f + dx, 8.5f, 7.6f + dx, 9.5f, 7.6f + dx, 10.8f);
                q.lineTo(7.6f + dx, 12.6f);
                q.lineTo(10.6f + dx, 12.6f);
                q.lineTo(10.6f + dx, 9.4f);
                q.lineTo(8.9f + dx, 9.4f);
                q.cubicTo(9.0f + dx, 8.9f, 9.4f + dx, 8.4f, 9.9f + dx, 8.2f);
                q.close();
                canvas.drawPath(q, fill);
            }
        }

        private void drawShuffle(Canvas canvas) {
            Path p = new Path();
            p.moveTo(4, 6);
            p.lineTo(7.2f, 6);
            p.cubicTo(11.2f, 6, 12.8f, 18, 16.8f, 18);
            p.lineTo(20, 18);
            p.moveTo(4, 18);
            p.lineTo(7.2f, 18);
            p.cubicTo(9.2f, 18, 10.4f, 15.9f, 11.4f, 13.5f);
            p.moveTo(12.6f, 10.5f);
            p.cubicTo(13.6f, 8.1f, 14.8f, 6, 16.8f, 6);
            p.lineTo(20, 6);
            // Kepala panah lurus rapi, ujung bulat.
            p.moveTo(17.4f, 3.4f);
            p.lineTo(20.2f, 6);
            p.lineTo(17.4f, 8.6f);
            p.moveTo(17.4f, 15.4f);
            p.lineTo(20.2f, 18);
            p.lineTo(17.4f, 20.6f);
            canvas.drawPath(p, stroke);
        }

        private void drawRepeat(Canvas canvas) {
            Path p = new Path();
            // Panah atas: garis + lengkung sudut menyatu.
            p.moveTo(20.5f, 7);
            p.lineTo(8.5f, 7);
            p.cubicTo(6.0f, 7, 4, 9.0f, 4, 11.5f);
            p.lineTo(4, 12.5f);
            // Panah bawah.
            p.moveTo(3.5f, 17);
            p.lineTo(15.5f, 17);
            p.cubicTo(18.0f, 17, 20, 15.0f, 20, 12.5f);
            p.lineTo(20, 11.5f);
            // Kepala panah lurus rapi.
            p.moveTo(17.2f, 3.7f);
            p.lineTo(20.5f, 7);
            p.lineTo(17.2f, 10.3f);
            p.moveTo(6.8f, 13.7f);
            p.lineTo(3.5f, 17);
            p.lineTo(6.8f, 20.3f);
            canvas.drawPath(p, stroke);
        }

        private void drawQueue(Canvas canvas) {
            // Dotted list.
            Path p = new Path();
            for (float y : new float[]{6.2f, 12f, 17.8f}) {
                p.moveTo(9, y);
                p.lineTo(20.5f, y);
                canvas.drawCircle(4.7f, y, 1.25f, fill);
            }
            canvas.drawPath(p, stroke);
        }

        private void drawStar(Canvas canvas) {
            float[][] pts = {{12, 4.2f}, {14.3f, 9.1f}, {19.7f, 9.8f},
                    {15.7f, 13.5f}, {16.7f, 18.8f}, {12, 16.2f},
                    {7.3f, 18.8f}, {8.3f, 13.5f}, {4.3f, 9.8f}, {9.7f, 9.1f}};
            Path p = new Path();
            p.moveTo(pts[0][0], pts[0][1]);
            for (int i = 1; i < pts.length; i++) p.lineTo(pts[i][0], pts[i][1]);
            p.close();
            if (filled) { canvas.drawPath(p, fill); canvas.drawPath(p, stroke); } // v1.8.6 bintang terisi penuh jelas
            else canvas.drawPath(p, stroke);
        }

        private void drawHeart(Canvas canvas) {
            Path p = new Path();
            p.moveTo(12, 20.2f);
            p.cubicTo(5.5f, 15.8f, 3.2f, 12.6f, 3.2f, 9.3f);
            p.cubicTo(3.2f, 6.4f, 5.3f, 4.3f, 8.1f, 4.3f);
            p.cubicTo(9.8f, 4.3f, 11.3f, 5.2f, 12, 6.6f);
            p.cubicTo(12.7f, 5.2f, 14.2f, 4.3f, 15.9f, 4.3f);
            p.cubicTo(18.7f, 4.3f, 20.8f, 6.4f, 20.8f, 9.3f);
            p.cubicTo(20.8f, 12.6f, 18.5f, 15.8f, 12, 20.2f);
            p.close();
            canvas.drawPath(p, filled ? fill : stroke);
        }

        private void drawSpeaker(Canvas canvas, boolean waves) {
            Path p = new Path();
            p.moveTo(4, 9.5f);
            p.lineTo(4, 14.5f);
            p.lineTo(7.5f, 14.5f);
            p.lineTo(12, 18.6f);
            p.lineTo(12, 5.4f);
            p.lineTo(7.5f, 9.5f);
            p.close();
            canvas.drawPath(p, fill);
            if (waves) {
                float sw = stroke.getStrokeWidth();
                stroke.setStrokeWidth(1.8f);
                canvas.drawArc(new RectF(8, 8, 16, 16), -40, 80, false, stroke);
                canvas.drawArc(new RectF(4.6f, 4.6f, 19.4f, 19.4f),
                        -40, 80, false, stroke);
                stroke.setStrokeWidth(sw);
            }
        }

        private void drawDoubleTriangle(Canvas canvas, boolean prev) {
            // v1.1.5: pointed tips (old flat 16-20 tip looked cut
            // off in Denny's screenshot), safe padding inside the
            // 56x36 space: x 6..50, y 7..29, tip point at y=18.
            float[][] first = prev
                    ? new float[][]{{50, 7}, {50, 29}, {29, 18}}
                    : new float[][]{{6, 7}, {6, 29}, {27, 18}};
            float[][] second = prev
                    ? new float[][]{{27, 7}, {27, 29}, {6, 18}}
                    : new float[][]{{29, 7}, {29, 29}, {50, 18}};
            for (float[][] tri : new float[][][]{first, second}) {
                Path p = new Path();
                p.moveTo(tri[0][0], tri[0][1]);
                p.lineTo(tri[1][0], tri[1][1]);
                p.lineTo(tri[2][0], tri[2][1]);
                p.close();
                canvas.drawPath(p, fill);
            }
        }
    }

    // ---- thin scrubber / volume slider -------------------------------------------


    /** "Lirik oleh" melengkung sejajar arc seekbar. */
    static class CurvedTextView extends TextView {
        private final Path path = new Path();
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        CurvedTextView(android.content.Context ctx) { super(ctx); }
        @Override protected void onDraw(Canvas canvas) {
            CharSequence cs = getText();
            if (cs == null || cs.length() == 0) return;
            String text = cs.toString();
            float d = getResources().getDisplayMetrics().density;
            Paint paint = getPaint();
            paint.setColor(getCurrentTextColor());
            float w = getWidth();
            // Arc sama seekbar (inset 40, rise 21) digeser naik:
            // baseline puncak 15dp, ujung 36dp dalam chipRow 36dp;
            // seekbar/layout tidak disentuh sama sekali.
            float inset = 40f * d, yEnd = 36f * d, yPeak = 15f * d;
            path.reset();
            path.moveTo(inset, yEnd);
            path.quadTo(w / 2f, yPeak - (yEnd - yPeak), w - inset, yEnd);
            float textW = paint.measureText(text);
            android.graphics.PathMeasure pm =
                    new android.graphics.PathMeasure(path, false);
            float baseSize = paint.getTextSize();
            if (textW > pm.getLength() && textW > 0) {
                paint.setTextSize(baseSize
                        * pm.getLength() / textW);
                textW = paint.measureText(text);
            }
            float offset = Math.max(0f, (pm.getLength() - textW) / 2f);
            canvas.drawTextOnPath(text, path, offset, 0f, paint);
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(Math.max(1f, 0.8f * d));
            linePaint.setColor(getCurrentTextColor());
            Path under = new Path();
            pm.getSegment(offset, offset + textW, under, true);
            canvas.save();
            canvas.translate(0f, 3f * d);
            canvas.drawPath(under, linePaint);
            canvas.restore();
            paint.setTextSize(baseSize);
        }
    }

    /** Sheet pemutar: sudut bulat morph lewat outline
     *  clip GPU. Radius hanya diperbarui per langkah 4dp
     *  (invalidateOutline = properti render node, isi
     *  sheet tidak digambar ulang), bukan clipPath +
     *  invalidate() tiap frame seperti sebelumnya. */
    static class SheetLayout extends FrameLayout {
        private float morphRadius = 0f;
        SheetLayout(android.content.Context ctx) {
            super(ctx);
            setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override public void getOutline(View v,
                        android.graphics.Outline o) {
                    if (v.getWidth() <= 0 || v.getHeight() <= 0) {
                        o.setEmpty();
                        return;
                    }
                    o.setRoundRect(0, 0, v.getWidth(),
                            v.getHeight(),
                            Math.max(0f, morphRadius));
                }
            });
        }
        void setMorphRadius(float radius) {
            float step = 4f * getResources()
                    .getDisplayMetrics().density;
            float q = Math.round(radius / step) * step;
            if (Math.abs(q - morphRadius) < 0.5f) return;
            morphRadius = q;
            invalidateOutline();
        }
    }

    static class ScrubberView extends View {
        interface Listener {
            void onScrub(float progress);
            void onRelease(float progress);
            default void onCancel() {}
        }
        private int activePointerId = -1;
        private float progressBeforeTouch = 0f;

        private final float trackDp, bgAlpha, fgAlpha;
        private float progress = 0f;
        private float thumbFrac = 0f;
        private Listener listener;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private ValueAnimator thumbAnim;
        private boolean arc = false;
        private boolean thumbVisible = true;
        private boolean eqPlaying = false;
        private boolean eqPaused = false; // v1.8.3 morph pemutar
        void setEqPaused(boolean p) {
            if (p != eqPaused) { eqPaused = p; invalidate(); }
        }
        private int eqSeed = 0;
        private int col1 = 0xFFFF9EC6, col2 = 0xFFB388FF;
        void setArc(boolean a) { arc = a; invalidate(); }
        void setThumbVisible(boolean v) { thumbVisible = v; invalidate(); }
        void setEqState(boolean playing, int seed) {
            if (playing != eqPlaying || seed != eqSeed) {
                eqPlaying = playing; eqSeed = seed; invalidate();
            }
        }
        void setColors(int c1, int c2) { col1 = c1; col2 = c2; invalidate(); }

        ScrubberView(android.content.Context ctx, float trackDp,
                     float bgAlpha, float fgAlpha) {
            super(ctx);
            this.trackDp = trackDp;
            this.bgAlpha = bgAlpha;
            this.fgAlpha = fgAlpha;
            // Audit v1.20-39: semantics SeekBar saja --
            // geometri arc, gambar, dan sentuhan tidak
            // berubah sama sekali. TalkBack bisa fokus,
            // membaca persen, dan menggeser naik/turun.
            setFocusable(true);
            setImportantForAccessibility(
                    IMPORTANT_FOR_ACCESSIBILITY_YES);
            setAccessibilityDelegate(new AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(
                        View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName("android.widget.SeekBar");
                    info.setRangeInfo(
                            AccessibilityNodeInfo.RangeInfo.obtain(
                                    AccessibilityNodeInfo.RangeInfo
                                            .RANGE_TYPE_PERCENT,
                                    0f, 100f, progress * 100f));
                    info.addAction(AccessibilityNodeInfo
                            .AccessibilityAction.ACTION_SCROLL_FORWARD);
                    info.addAction(AccessibilityNodeInfo
                            .AccessibilityAction.ACTION_SCROLL_BACKWARD);
                    info.addAction(AccessibilityNodeInfo
                            .AccessibilityAction.ACTION_SET_PROGRESS);
                }

                @Override public boolean performAccessibilityAction(
                        View host, int action, Bundle args) {
                    float next = Float.NaN;
                    if (action == AccessibilityNodeInfo
                            .ACTION_SCROLL_FORWARD) {
                        next = progress + 0.05f;
                    } else if (action == AccessibilityNodeInfo
                            .ACTION_SCROLL_BACKWARD) {
                        next = progress - 0.05f;
                    } else if (action == android.R.id.accessibilityActionSetProgress && args != null) {
                        next = args.getFloat(AccessibilityNodeInfo
                                .ACTION_ARGUMENT_PROGRESS_VALUE,
                                progress * 100f) / 100f;
                    }
                    if (Float.isNaN(next)
                            || Float.isInfinite(next)) {
                        return super.performAccessibilityAction(
                                host, action, args);
                    }
                    next = Math.max(0f, Math.min(1f, next));
                    progress = next;
                    invalidate();
                    if (listener != null) {
                        listener.onScrub(next);
                        listener.onRelease(next);
                    }
                    host.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SELECTED);
                    return true;
                }
            });
        }

        void setListener(Listener l) { listener = l; }

        void setProgress(float p) {
            if (Float.isNaN(p) || Float.isInfinite(p)) return;
            p = Math.max(0f, Math.min(1f, p));
            if (Math.abs(p - progress) > 0.0005f) {
                progress = p;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float d = getResources().getDisplayMetrics().density;
            float trackH = trackDp * d;
            float w = getWidth();
            if (arc) {
                // v1.6.7 seekbar melengkung: ujung rendah,
                // tengah naik; gradien warna dinamis cover.
                float y0 = 32f * d; // ujung arc y32 dalam seekWrap 54dp
                // v1.7.9: arc naik + sedikit lebih lengkung
                // kelihatan (v1.7.8 cuma +3,7dp, tidak terasa).
                float yPeak = 11f * d; // rise 21dp, lengkung mock (ukur piksel v1.9.0 terlalu melengkung)
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeWidth(trackH);
                // v1.8.2: arc dipotong 40dp tiap ujung buat
                // waktu miring; y0/yPeak/kontrol sama =
                // lengkungan sama, tangent ujung ~12 derajat.
                float arcInset = 40f * d; // ujung x68/325 layar 393dp (padding lower 28+40)
                Path full = new Path();
                full.moveTo(arcInset, y0);
                full.quadTo(w / 2f, yPeak - (y0 - yPeak) * 1.0f, // v1.8.4 lengkung foto
                        w - arcInset, y0);
                paint.setShader(null);
                paint.setColor(Color.argb(Math.round(bgAlpha * 255),
                        Color.red(col2), Color.green(col2),
                        Color.blue(col2)));
                canvas.drawPath(full, paint);
                if (progress > 0) {
                    android.graphics.PathMeasure pm =
                            new android.graphics.PathMeasure(full, false);
                    Path part = new Path();
                    pm.getSegment(0, pm.getLength() * progress, part, true);
                    paint.setShader(new LinearGradient(0, 0, w, 0,
                            new int[]{col1, col2}, null,
                            Shader.TileMode.CLAMP));
                    paint.setColor(Color.WHITE);
                    canvas.drawPath(part, paint);
                    paint.setShader(null);
                    // Titik putih di ujung progress dihilangkan
                    // (Denny, 2026-12-28: mengganggu). Posisi
                    // tetap terbaca dari warna arc yang terisi,
                    // dan seekbar tetap bisa disentuh/digeser di
                    // sepanjang arc (onTouchEvent tidak berubah).
                }
                // v1.6.8 equalizer: garis kecil nempel di bawah
                // arc mengikuti lengkungan (video Denny).
                // Simulasi mengikuti lagu: benih dari videoId,
                // bergerak hanya saat lagu jalan, diam saat
                // pause. Visualizer nyata butuh izin
                // RECORD_AUDIO + audio session PlayerService
                // terkunci, jadi tidak dipakai.
                {
                    android.graphics.PathMeasure pm2 =
                            new android.graphics.PathMeasure(full, false);
                    float len = pm2.getLength();
                    int bars = 60; // v1.8.2 span arc lebih pendek
                    long now = System.currentTimeMillis();
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeCap(Paint.Cap.ROUND);
                    paint.setStrokeWidth(1.4f * d);
                    paint.setShader(new LinearGradient(0, 0, w, 0,
                            new int[]{col1, col2}, null,
                            Shader.TileMode.CLAMP));
                    float[] pos = new float[2];
                    for (int i = 0; i < bars; i++) {
                        float f = (i + 0.5f) / bars;
                        pm2.getPosTan(len * f, pos, null);
                        double ph = eqSeed * 0.001 + i * 1.37;
                        double t = eqPlaying ? now / 160.0 : 0;
                        double amp = eqPlaying
                                ? 0.25 + 0.75 * Math.abs(Math.sin(t + ph)
                                        * Math.sin(t * 0.37 + ph * 2.1))
                                : 0.0; // pause: diam rata seragam
                        float h = (float) (3.5f + 8f * amp) * d; // eq dipanjangkan lagi (maks 11,5dp), nempel bawah lengkung
                        paint.setAlpha(f <= progress ? 235 : 110);
                        canvas.drawLine(pos[0], pos[1] + 3.5f * d,
                                pos[0], pos[1] + 3.5f * d + h, paint);
                    }
                    paint.setAlpha(255);
                    paint.setShader(null);
                    if (eqPlaying && !eqPaused
                            && getVisibility() == View.VISIBLE)
                        postInvalidateDelayed(90);
                }
                paint.setStyle(Paint.Style.FILL);
                return;
            }
            float cy = getHeight() / 2f;
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(null);
            paint.setColor(Color.argb(Math.round(bgAlpha * 255),
                    Color.red(col2), Color.green(col2), Color.blue(col2)));
            canvas.drawRoundRect(new RectF(0, cy - trackH / 2f, w,
                    cy + trackH / 2f), trackH / 2f, trackH / 2f, paint);
            float pw = Math.max(trackH, progress * w);
            if (progress > 0) {
                paint.setShader(new LinearGradient(0, 0, w, 0,
                        new int[]{col1, col2}, null, Shader.TileMode.CLAMP));
                paint.setColor(Color.WHITE);
                canvas.drawRoundRect(new RectF(0, cy - trackH / 2f, pw,
                        cy + trackH / 2f), trackH / 2f, trackH / 2f, paint);
                paint.setShader(null);
            }
            if (thumbVisible) {
                float r = (3.2f + 4.3f * thumbFrac) * d;
                paint.setColor(Color.WHITE);
                canvas.drawCircle(progress * w, cy, r, paint);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                activePointerId = e.getPointerId(0);
                progressBeforeTouch = progress;
            }
            int pi = activePointerId < 0 ? 0
                    : e.findPointerIndex(activePointerId);
            if (pi < 0) return true;
            float x = e.getX(pi);
            float p;
            if (arc && getWidth() > 0) {
                float d = getResources().getDisplayMetrics().density;
                p = Math.max(0f, Math.min(1f,
                        (x - 40f * d) / (getWidth() - 80f * d)));
            } else {
                p = getWidth() > 0 ? Math.max(0f, Math.min(1f,
                        x / getWidth())) : 0f;
            }
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    animateThumb(1f);
                    progress = p;
                    invalidate();
                    if (listener != null) listener.onScrub(p);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    progress = p;
                    invalidate();
                    if (listener != null) listener.onScrub(p);
                    return true;
                case MotionEvent.ACTION_UP:
                    activePointerId = -1;
                    animateThumb(0f);
                    if (listener != null) listener.onRelease(p);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    activePointerId = -1;
                    animateThumb(0f);
                    progress = progressBeforeTouch;
                    invalidate();
                    if (listener != null) listener.onCancel();
                    return true;
                default:
                    return super.onTouchEvent(e);
            }
        }

        private void animateThumb(float to) {
            if (thumbAnim != null) thumbAnim.cancel();
            thumbAnim = ValueAnimator.ofFloat(thumbFrac, to);
            thumbAnim.setDuration(Ui.animMs(getContext(), 180));
            thumbAnim.addUpdateListener(a -> {
                thumbFrac = (Float) a.getAnimatedValue();
                invalidate();
            });
            thumbAnim.start();
        }
    }

    // ---- buffering spinner + queue equalizer --------------------------------------

    static class SpinnerView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SpinnerView(android.content.Context ctx) {
            super(ctx);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(Color.WHITE);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float d = getResources().getDisplayMetrics().density;
            paint.setStrokeWidth(2f * d);
            float inset = 3f * d;
            RectF rect = new RectF(inset, inset,
                    getWidth() - inset, getHeight() - inset);
            float rot = (System.currentTimeMillis() % 800) / 800f * 360f;
            canvas.drawArc(rect, rot, 265, false, paint);
            if (getVisibility() == View.VISIBLE) postInvalidateDelayed(30);
        }
    }

    static class EqView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean playing = true;
        void setPlaying(boolean p) {
            if (p != playing) { playing = p; invalidate(); }
        }

        EqView(android.content.Context ctx) {
            super(ctx);
            paint.setColor(ACCENT);
            paint.setStyle(Paint.Style.FILL);
            setImportantForAccessibility(
                    IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float d = getResources().getDisplayMetrics().density;
            float barW = 3f * d, gap = 2.5f * d;
            long now = System.currentTimeMillis();
            for (int i = 0; i < 3; i++) {
                double phase = now / 280.0 + i * 1.7;
                float frac = playing
                        ? 0.3f + 0.7f * (float) Math.abs(Math.sin(phase))
                        : 0.3f;
                float h = getHeight() * frac;
                float left = i * (barW + gap);
                canvas.drawRoundRect(new RectF(left, getHeight() - h,
                        left + barW, getHeight()), barW / 2f, barW / 2f, paint);
            }
            if (playing && getVisibility() == View.VISIBLE) {
                postInvalidateDelayed(90);
            }
        }
    }

    // ---- rounded-corner image ------------------------------------------------------

    static class RoundedImageView extends ImageView {
        private float radius = 0f;
        private boolean topCrop = false;
        void setTopCrop(boolean v) { topCrop = v; invalidate(); }
        private final Path clip = new Path();
        private Bitmap blendFrom, blendTo;
        private float blend = 0f;
        private final Paint blendPaint = new Paint(Paint.ANTI_ALIAS_FLAG
                | Paint.FILTER_BITMAP_FLAG);

        void setBlendBitmaps(Bitmap from, Bitmap to) {
            blendFrom = from;
            blendTo = to;
            invalidate();
        }

        void setBlend(float f) {
            blend = f;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (blendFrom == null && blendTo == null) {
                // v1.5.6: CENTER_CROP memotong atas+bawah sama
                // rata -- itu penyebab atas cover kepotong.
                // Top-crop: skala penuh lebar, atas utuh di y=0,
                // yang terpotong hanya bawah (area fade).
                if (topCrop && getDrawable() instanceof
                        android.graphics.drawable.BitmapDrawable) {
                    Bitmap bmp = ((android.graphics.drawable
                            .BitmapDrawable) getDrawable()).getBitmap();
                    if (bmp != null && !bmp.isRecycled()) {
                        drawCropped(canvas, bmp, 255);
                        return;
                    }
                }
                super.onDraw(canvas);
                return;
            }
            if (blendFrom != null) drawCropped(canvas, blendFrom, 255);
            if (blendTo != null && blend > 0f) {
                drawCropped(canvas, blendTo, Math.round(blend * 255));
            }
        }

        private void drawCropped(Canvas canvas, Bitmap bmp, int alpha) {
            float scale = Math.max((float) getWidth() / bmp.getWidth(),
                    (float) getHeight() / bmp.getHeight());
            float w = bmp.getWidth() * scale, h = bmp.getHeight() * scale;
            float left = (getWidth() - w) / 2f;
            float top = topCrop ? 0f : (getHeight() - h) / 2f;
            blendPaint.setAlpha(alpha);
            canvas.drawBitmap(bmp, null,
                    new RectF(left, top, left + w, top + h), blendPaint);
        }

        RoundedImageView(android.content.Context ctx) {
            super(ctx);
        }

        void setRadius(float r) {
            if (Math.abs(r - radius) > 0.5f) {
                radius = r;
                invalidate();
            }
        }

        @Override
        public void draw(Canvas canvas) {
            if (radius <= 0.5f) {
                super.draw(canvas);
                return;
            }
            clip.reset();
            clip.addRoundRect(new RectF(0, 0, getWidth(), getHeight()),
                    radius, radius, Path.Direction.CW);
            int save = canvas.save();
            canvas.clipPath(clip);
            super.draw(canvas);
            canvas.restoreToCount(save);
        }
    }

    // ---- tiny bitmap loader with cache ----------------------------------------------

    static class ImageLoader {
        interface Callback { void onBitmap(Bitmap bmp); }

        // Audit v1.20-42: dulu cache 80 ENTRI (bukan byte:
        // 80 cover 800px bisa ratusan MB), executor cached
        // tak terbatas, dan unduhan sama tidak di-dedupe.
        // Sekarang delegasi penuh ke Img bersama: cache
        // LRU byte-bounded 24MB, executor tetap 6 thread,
        // in-flight dedupe per URL.
        static Bitmap peek(String url) {
            return Img.peek(url);
        }

        static void load(String url, int targetPx, Callback cb) {
            Img.load(url, targetPx, bmp -> {
                try { cb.onBitmap(bmp); } catch (Throwable ignored) {}
            });
        }
    }
}
