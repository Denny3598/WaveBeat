package com.denny.music;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Jelajahi (mood/genre duotone tiles + in-tab mood page) and Radio
 * (dynamic blurred tiles that play + mix shelves), full-native v1.0.9.
 * Proportions/colours ported from the approved index.html:
 * .mood-tile / loadExplore / moodCover and .radio-grad / renderRadio.
 */
public final class TabsExploreRadio {

    private TabsExploreRadio() {}

    public static Host.TabPage explore(Host h) { return new ExplorePage(h); }

    public static Host.TabPage radio(Host h) { return new RadioPage(h); }

    // ------------------------------------------------------------------
    // shared helpers
    // ------------------------------------------------------------------

    private static String nz(String s) { return s == null ? "" : s; }

    private static int screenW(Context ctx) {
        return ctx.getResources().getDisplayMetrics().widthPixels;
    }

    /** Lebar konten nyata (split-screen/foldable), bukan
     *  widthPixels layar penuh yang basi saat jendela
     *  berubah ukuran. Dibatasi supaya tablet tidak
     *  meregangkan tile tanpa batas. */
    private static int contentW(Context ctx, View root) {
        int w = root != null && root.getWidth() > 0
                ? root.getWidth() : screenW(ctx);
        return Math.min(w, Ui.dp(ctx, 1080));
    }

    private static int columnsFor(Context ctx, View root,
                                  int phoneCols) {
        int dpW = Math.round(contentW(ctx, root)
                / ctx.getResources().getDisplayMetrics().density);
        if (dpW >= 840) return phoneCols + 2;
        if (dpW >= 600) return phoneCols + 1;
        return phoneCols;
    }

    private static void heading(View v) {
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            v.setAccessibilityHeading(true);
        }
    }

    /** Keterangan jujur item yang tidak bisa ditampilkan. */
    private static String droppedNote(Api.Section sec) {
        if (sec == null || sec.droppedCount <= 0) return "";
        return sec.droppedCount
                + " item tidak bisa ditampilkan di sini.";
    }

    /** Bottom space so content clears the dock + mini player. */
    private static int bottomPad(Host h) {
        return h.insetBottom() + Ui.dp(h.ctx(), 148);
    }

    /** FrameLayout that clips its children to a rounded rect. */
    private static class ClipFrame extends FrameLayout {
        private final float radius;
        private final Path clip = new Path();

        ClipFrame(Context ctx, float radiusDp) {
            super(ctx);
            radius = Ui.dp(ctx, radiusDp);
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            if (getWidth() <= 0 || getHeight() <= 0) {
                super.dispatchDraw(canvas);
                return;
            }
            clip.reset();
            clip.addRoundRect(new RectF(0, 0, getWidth(), getHeight()),
                    radius, radius, Path.Direction.CW);
            int save = canvas.save();
            try {
                canvas.clipPath(clip);
                super.dispatchDraw(canvas);
            } catch (Throwable ignored) {
            } finally {
                canvas.restoreToCount(save);
            }
        }
    }

    /** Vertical black gradient shade (CSS linear-gradient port). */
    private static class Shade extends View {
        private final int[] colors;
        private final float[] positions;
        private final Paint paint = new Paint();
        private int cachedH = -1;

        Shade(Context ctx, int[] colors, float[] positions) {
            super(ctx);
            this.colors = colors;
            this.positions = positions;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int h = getHeight();
            if (h <= 0 || getWidth() <= 0) return;
            if (h != cachedH) {
                cachedH = h;
                paint.setShader(new LinearGradient(0, 0, 0, h,
                        colors, positions, Shader.TileMode.CLAMP));
            }
            canvas.drawRect(0, 0, getWidth(), h, paint);
        }
    }

    private static ScrollView scrollOf(Context ctx, LinearLayout column) {
        ScrollView sv = new Ui.StickyScrollView(ctx);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFillViewport(true);
        sv.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    private static LinearLayout columnOf(Context ctx) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        return col;
    }

    // ==================================================================
    // Jelajahi
    // ==================================================================

    /** Mood cover URLs + shelves, kept across tab rebuilds (web caches too). */
    private static final ConcurrentHashMap<String, String> COVER_CACHE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, List<Api.Section>> SHELF_CACHE =
            new ConcurrentHashMap<>();

    private static void capCache(ConcurrentHashMap<?, ?> cache,
                                 int max) {
        // Cache statis tanpa batas tumbuh terus selama
        // proses hidup (ganti akun/bahasa menambah kunci).
        if (cache.size() > max) cache.clear();
    }

    private static String moodKey(Api.Mood m) {
        return nz(m.browseId) + "|" + nz(m.params);
    }

    /** mixRgb port: channel += (target - channel) * amt, rounded. */
    private static int mixChannel(int c, int target, float amt) {
        return Math.round(c + (target - c) * amt);
    }

    private static int[] mixRgb(int argb, int target, float amt) {
        return new int[]{
                mixChannel(Color.red(argb), target, amt),
                mixChannel(Color.green(argb), target, amt),
                mixChannel(Color.blue(argb), target, amt)};
    }

    private static int rgb(int[] c) {
        return Color.rgb(c[0], c[1], c[2]);
    }

    /**
     * Duotone ColorMatrix exactly as the SVG feColorMatrix in loadExplore:
     * luminance (0.299/0.587/0.114) mapped shadow -> highlight per channel.
     * Android offsets are 0..255 (SVG used 0..1), coefficients identical.
     */
    private static ColorMatrixColorFilter duotoneFilter(int[] shadow,
                                                        int[] highlight) {
        float[] m = new float[20];
        for (int c = 0; c < 3; c++) {
            float span = (highlight[c] - shadow[c]) / 255f;
            m[c * 5] = span * 0.299f;
            m[c * 5 + 1] = span * 0.587f;
            m[c * 5 + 2] = span * 0.114f;
            m[c * 5 + 3] = 0f;
            m[c * 5 + 4] = shadow[c];
        }
        m[18] = 1f;
        return new ColorMatrixColorFilter(new ColorMatrix(m));
    }

    private static class ExplorePage implements Host.TabPage {
        private final Host host;
        private final Context ctx;
        private final FrameLayout root;
        private final LinearLayout column;
        private final LinearLayout body;

        private final ScrollView exploreScroll;

        // in-tab mood page (overlay inside the tab)
        private final FrameLayout moodPage;
        private final LinearLayout moodColumn;
        private final LinearLayout moodBody;
        private ScrollView moodScroll;
        private boolean moodClosing = false;
        private String cacheScope() {
            return nz(host.accountKey()) + "|"
                    + ContentLocale.hl() + "/" + ContentLocale.gl()
                    + "|";
        }

        private String scopedMoodKey(Api.Mood m) {
            return cacheScope() + moodKey(m);
        }

        private Api.Mood currentMood;
        private List<Api.Section> currentSections;
        private int moodGen = 0;

        private List<Api.Mood> moods;
        private boolean loaded = false;
        private boolean loading = false;
        private int gen = 0;
        private boolean lastDark;
        private int lastWidth;
        private String lastPhoto;
        private String lastAccount = null;

        // mood covers: lazy, max 3 concurrent (moodCover port)
        private final ArrayDeque<Runnable> coverQueue = new ArrayDeque<>();
        private final java.util.Set<String> coverQueued =
                new java.util.HashSet<>();
        private int coverActive = 0;

        ExplorePage(Host h) {
            host = h;
            ctx = h.ctx();
            lastDark = h.dark();
            lastWidth = screenW(ctx);
            lastPhoto = nz(h.accountPhoto());

            root = new FrameLayout(ctx);
            root.setBackgroundColor(Ui.palette(h.dark()).bg);

            column = columnOf(ctx);
            column.setPadding(0, 0, 0, bottomPad(h));
            View exploreHeader = Ui.header(h, "Jelajahi", null);
            column.addView(exploreHeader);
            body = columnOf(ctx);
            body.setAccessibilityLiveRegion(
                    View.ACCESSIBILITY_LIVE_REGION_POLITE);
            column.addView(body);
            ScrollView scroll = scrollOf(ctx, column);
            exploreScroll = scroll;
            root.addView(scroll, Ui.matchParent());
            Ui.stickyHeaderButtons(exploreHeader);
            h.registerScroll(scroll);
            Ui.pullRefresh(h, scroll, () -> refresh(true));

            moodColumn = columnOf(ctx);
            moodColumn.setPadding(0, 0, 0, bottomPad(h));
            moodBody = columnOf(ctx);
            moodBody.setAccessibilityLiveRegion(
                    View.ACCESSIBILITY_LIVE_REGION_POLITE);
            moodScroll = scrollOf(ctx, moodColumn);
            moodPage = new FrameLayout(ctx);
            moodPage.setBackgroundColor(Ui.palette(h.dark()).bg);
            moodPage.addView(moodScroll, Ui.matchParent());
            moodPage.setVisibility(View.GONE);
            root.addView(moodPage, Ui.matchParent());
            h.registerScroll(moodScroll);
            Ui.pullRefresh(h, moodScroll, () -> {
                if (currentMood != null) loadMood(currentMood, true);
            });

            showLoading();
        }

        @Override public View view() { return root; }

        @Override public boolean handleBack() {
            if (moodPage.getVisibility() == View.VISIBLE) {
                if (!moodClosing) closeMood();
                return true;
            }
            return false;
        }

        @Override
        public void onShow() {
            String acc0 = nz(host.accountKey());
            if (lastAccount != null && !acc0.equals(lastAccount)) {
                // Ganti akun: halaman mood akun lama ditutup
                // dan dibersihkan, bukan tetap terlihat/bisa
                // diketuk di atas grid akun baru.
                moodGen++;
                gen++;
                moodClosing = false;
                moodPage.animate().cancel();
                moodPage.setVisibility(View.GONE);
                moodPage.setTranslationX(0);
                moodPage.setTranslationY(0);
                moodPage.setAlpha(1f);
                Ui.pageUnderReset(null, exploreScroll);
                currentMood = null;
                currentSections = null;
                moodBody.removeAllViews();
                synchronized (coverQueue) {
                    coverQueue.clear();
                    coverQueued.clear();
                }
                loaded = false;
                moods = null;
                Api.invalidateMoods();
                Api.invalidatePageCache("browse|");
            }
            lastAccount = acc0;
            boolean darkChanged = host.dark() != lastDark;
            boolean widthChanged = screenW(ctx) != lastWidth;
            if (darkChanged || widthChanged) {
                lastDark = host.dark();
                lastWidth = screenW(ctx);
                root.setBackgroundColor(Ui.palette(host.dark()).bg);
                moodPage.setBackgroundColor(Ui.palette(host.dark()).bg);
                replaceHeader();
                if (moods != null && !moods.isEmpty()) renderGrid();
                if (currentMood != null
                        && moodPage.getVisibility() == View.VISIBLE) {
                    renderMoodHead();
                    if (currentSections != null) renderMoodSections();
                }
            } else if (!nz(host.accountPhoto()).equals(lastPhoto)) {
                replaceHeader();
            }
            if (!loaded && !loading) load();
        }

        @Override
        public void refresh(boolean force) {
            if (force) {
                gen++; // hasil muatan lama dibuang
                synchronized (coverQueue) {
                    coverQueue.clear();
                    coverQueued.clear();
                }
                loading = false;
                loaded = false;
                COVER_CACHE.clear();
                SHELF_CACHE.clear();
                Api.invalidateMoods();
                Api.invalidatePageCache("browse|");
            }
            if (loading) return;
            if (loaded && !force) return;
            load();
        }

        private void replaceHeader() {
            lastPhoto = nz(host.accountPhoto());
            column.removeViewAt(0);
            View header = Ui.header(host, "Jelajahi", null);
            column.addView(header, 0);
            Ui.stickyHeaderButtons(header);
        }

        private void showLoading() {
            body.removeAllViews();
            body.addView(Ui.loading(host, "Memuat Jelajahi…"));
        }

        private void load() {
            loading = true;
            final int myGen = ++gen;
            if (!loaded) showLoading();
            Ui.io(() -> {
                Api.MoodListResult res = Api.moodsResult();
                List<Api.Mood> result = res == null ? null : res.moods;
                final boolean failed = res != null
                        && (res.failed || res.incomplete);
                final boolean authExpired = res != null
                        && res.authExpired;
                final List<Api.Mood> clean = new ArrayList<>();
                java.util.Set<String> seenMoods =
                        new java.util.HashSet<>();
                if (result != null) {
                    for (Api.Mood m : result) {
                        if (m != null && !nz(m.title).trim().isEmpty()
                                && !nz(m.browseId).isEmpty()
                                && seenMoods.add(moodKey(m))) {
                            clean.add(m);
                        }
                    }
                }
                Ui.main(() -> {
                    if (myGen != gen) return;
                    loading = false;
                    if (clean.isEmpty()) {
                        loaded = false;
                        body.removeAllViews();
                        body.addView(Ui.empty(host,
                                authExpired
                                        ? "Sesi berakhir. Masuk lagi "
                                                + "untuk melihat Jelajahi."
                                        : failed
                                                ? "Jelajahi tidak bisa "
                                                        + "dimuat. Periksa "
                                                        + "koneksi internetmu."
                                                : "Belum ada kategori "
                                                        + "Jelajahi saat ini.",
                                failed || authExpired
                                        ? () -> refresh(true) : null));
                    } else {
                        moods = clean;
                        loaded = true;
                        renderGrid();
                    }
                });
            });
        }

        /** Grid mood: 2 kolom di HP (padding 20, gap 12,
         *  rasio 1.72, radius 18 seperti contoh), kolom
         *  bertambah di layar lebar/split. */
        private void renderGrid() {
            body.removeAllViews();
            if (moods == null) return;
            final int myGen = gen;
            int cols = columnsFor(ctx, root, 2);
            int pad = Ui.dp(ctx, 20);
            int gap = Ui.dp(ctx, 6);
            int tileW = (contentW(ctx, root) - pad * 2
                    - gap * (cols - 1)) / cols;
            int tileH = Math.round(tileW / 1.72f);
            for (int i = 0; i < moods.size(); i += cols) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(pad, 0, pad, 0);
                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, tileH);
                rowLp.topMargin = Ui.dp(ctx, i == 0 ? 14 : 9);
                row.setLayoutParams(rowLp);
                for (int c = 0; c < cols && i + c < moods.size(); c++) {
                    LinearLayout.LayoutParams lp2 =
                            new LinearLayout.LayoutParams(tileW, tileH);
                    if (c > 0) lp2.leftMargin = gap;
                    row.addView(moodTile(moods.get(i + c),
                            tileW, tileH, myGen), lp2);
                }
                body.addView(row);
            }
        }

        private View moodTile(final Api.Mood mood, int tileW, int tileH,
                              int myGen) {
            int base = mood.color != 0
                    ? (mood.color | 0xFF000000)
                    : Color.rgb(140, 140, 160);
            int stripe = rgb(mixRgb(base, 0, 0.08f));
            int[] shadow = mixRgb(base, 0, 0.68f);
            int[] highlight = mixRgb(base, 255, 0.32f);

            ClipFrame tile = new ClipFrame(ctx, 18);
            tile.setBackground(Ui.rounded(stripe, Ui.dp(ctx, 18)));
            Ui.rippleWhite(tile, 18);
            tile.setClickable(true);
            Ui.a11y(tile, nz(mood.title), null);

            // right cover, 72% wide, duotone
            final ImageView cover = new ImageView(ctx);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setColorFilter(duotoneFilter(shadow, highlight));
            cover.setAlpha(0f);
            FrameLayout.LayoutParams coverLp = new FrameLayout.LayoutParams(
                    Math.round(tileW * 0.72f), tileH);
            coverLp.gravity = Gravity.TOP | Gravity.END;
            tile.addView(cover, coverLp);

            // top black gradient: rgba(0,0,0,.24) -> transparent at 62%
            tile.addView(new Shade(ctx,
                    new int[]{0x3D000000, 0x00000000},
                    new float[]{0f, 0.62f}), Ui.matchParent());

            TextView title = Ui.text(ctx, nz(mood.title), 17, true, Color.WHITE);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setLineSpacing(0, 1.25f);
            title.setShadowLayer(Ui.dp(ctx, 6), 0, Ui.dp(ctx, 1), 0x59000000);
            FrameLayout.LayoutParams titleLp = new FrameLayout.LayoutParams(
                    Math.round(tileW * 0.88f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            titleLp.gravity = Gravity.TOP | Gravity.START;
            titleLp.leftMargin = Ui.dp(ctx, 14);
            titleLp.topMargin = Ui.dp(ctx, 12);
            tile.addView(title, titleLp);

            tile.setOnClickListener(v -> openMood(mood));
            enqueueCover(mood, cover, myGen);
            return tile;
        }

        // ---- lazy covers, max 3 concurrent ----

        private void enqueueCover(final Api.Mood mood, final ImageView cover,
                                  final int myGen) {
            String key = scopedMoodKey(mood) + "@" + myGen;
            synchronized (coverQueue) {
                if (!coverQueued.add(key)) return; // sudah antre
                coverQueue.add(() -> {
                    synchronized (coverQueue) {
                        coverQueued.remove(key);
                    }
                    fetchCover(mood, cover, myGen);
                });
            }
            pumpCovers();
        }

        private void pumpCovers() {
            List<Runnable> start = new ArrayList<>();
            synchronized (coverQueue) {
                while (coverActive < 3 && !coverQueue.isEmpty()) {
                    coverActive++;
                    start.add(coverQueue.poll());
                }
            }
            for (Runnable r : start) r.run();
        }

        private void coverDone() {
            synchronized (coverQueue) {
                coverActive = Math.max(0, coverActive - 1);
            }
            pumpCovers();
        }

        private void fetchCover(final Api.Mood mood, final ImageView cover,
                                final int myGen) {
            String known = !nz(mood.thumbnail).isEmpty()
                    ? mood.thumbnail : COVER_CACHE.get(scopedMoodKey(mood));
            if (known != null && !known.isEmpty()) {
                loadCoverBitmap(known, cover);
                return;
            }
            if (myGen != gen) { // grid rebuilt; don't waste a browse call
                coverDone();
                return;
            }
            // Cover mood butuh browse per mood: jangan bakar
            // data saat mode offline / hemat data seluler.
            // Tile tetap tampil dengan warna duotone-nya.
            if (AudioFx.isOfflineMode(ctx)
                    || AudioFx.dataSaverOnMobile(ctx)) {
                coverDone();
                return;
            }
            Ui.io(() -> {
                String url = "";
                Api.SectionsResult res = Api.browseShelvesResult(
                        mood.browseId, mood.params);
                List<Api.Section> shelves = res == null
                        ? null : res.sections;
                if (shelves != null && !shelves.isEmpty()
                        && res != null && !res.incomplete
                        && !res.failed) {
                    // Simpan versi bersih yang sama dengan
                    // loadMood, bukan rak mentah.
                    capCache(SHELF_CACHE, 48);
                    SHELF_CACHE.put(scopedMoodKey(mood),
                            cleanSections(shelves));
                    outer:
                    for (Api.Section s : shelves) {
                        if (s == null || s.items == null) continue;
                        for (Api.Item item : s.items) {
                            if (item != null && !nz(item.thumbnail).isEmpty()) {
                                url = item.thumbnail;
                                break outer;
                            }
                        }
                    }
                }
                if (!url.isEmpty()) {
                    capCache(COVER_CACHE, 96);
                    COVER_CACHE.put(scopedMoodKey(mood), url);
                    Api.rememberMoodCover(mood, url);
                }
                final String found = url;
                Ui.main(() -> {
                    if (found.isEmpty()) coverDone();
                    else loadCoverBitmap(found, cover);
                });
            });
        }

        private void loadCoverBitmap(String url, final ImageView cover) {
            Img.load(Img.thumb(url, 420), 420, bmp -> {
                if (bmp != null) {
                    cover.setImageBitmap(bmp);
                    cover.animate().alpha(1f)
                            .setDuration(Ui.animMs(ctx, 260)).start();
                }
                coverDone();
            });
        }

        // ---- in-tab mood page ----

        private void openMood(Api.Mood mood) {
            currentMood = mood;
            currentSections = null;
            moodClosing = false;
            moodPage.animate().cancel();
            renderMoodHead();
            moodBody.removeAllViews();
            moodPage.setVisibility(View.VISIBLE);
            moodPage.setClickable(true);
            if (moodScroll != null) moodScroll.setClickable(true);
            moodPage.setTranslationY(0);
            moodPage.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            if (moodScroll != null) moodScroll.scrollTo(0, 0);
            // Masuk seperti subhalaman Pengaturan (Beta
            // v1.29.32): dari kanan, grid Jelajahi bergeser
            // 25% ke kiri + meredup.
            Ui.pageEnter(ctx, moodPage, null, null,
                    exploreScroll);
            loadMood(mood, false);
        }

        private void closeMood() {
            if (moodClosing) return;
            final int myGen = ++moodGen; // drop in-flight result
            currentMood = null;
            currentSections = null;
            moodClosing = true;
            // Selama animasi keluar halaman tidak menerima
            // sentuhan/TalkBack; end-action hanya berlaku
            // untuk penutupan ini (animasi dibatalkan oleh
            // openMood tidak boleh menghapus halaman baru).
            moodPage.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            Ui.disableTouchRecursive(moodPage);
            if (moodPage.getVisibility() == View.VISIBLE) {
                // Kembali terbalik persis ke grid Jelajahi.
                Ui.pageExit(ctx, moodPage, null, () -> {
                    if (myGen != moodGen) return;
                    moodClosing = false;
                    moodPage.setVisibility(View.GONE);
                    moodPage.setTranslationX(0);
                    moodBody.removeAllViews();
                }, exploreScroll);
            } else {
                moodClosing = false;
                moodPage.setVisibility(View.GONE);
                moodPage.setTranslationX(0);
                moodBody.removeAllViews();
                Ui.pageUnderReset(null, exploreScroll);
            }
        }

        private void renderMoodHead() {
            moodColumn.removeAllViews();
            LinearLayout head = new LinearLayout(ctx);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(Ui.dp(ctx, 20), host.insetTop() + Ui.dp(ctx, 12),
                    Ui.dp(ctx, 20), Ui.dp(ctx, 4));
            View back = Ui.topGlassCircle(host,
                    Ui.IconView.CHEVRON_LEFT, v -> closeMood(),
                    Ui.TAB_HEADER_CIRCLE_DP);
            Ui.a11y(back, "Kembali", null);
            head.addView(back);
            Ui.P p = Ui.palette(host.dark());
            TextView title = Ui.oneLine(Ui.text(ctx,
                    currentMood == null ? "" : nz(currentMood.title),
                    26, true, p.text));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = Ui.dp(ctx, 14);
            heading(title);
            title.setTag(Ui.STICKY_SCROLL_AWAY_TAG);
            head.addView(title, tlp);
            moodColumn.addView(head);
            Ui.stickyHeaderButtons(head);
            moodColumn.addView(moodBody);
        }

        private void loadMood(final Api.Mood mood, boolean force) {
            final int myGen = ++moodGen;
            List<Api.Section> cached = force ? null : SHELF_CACHE.get(scopedMoodKey(mood));
            if (cached != null && !cached.isEmpty()) {
                currentSections = cached;
                renderMoodSections();
                return;
            }
            moodBody.removeAllViews();
            moodBody.addView(Ui.loading(host, "Memuat…"));
            Ui.io(() -> {
                Api.SectionsResult res = Api.browseShelvesResult(
                        mood.browseId, mood.params);
                List<Api.Section> result = res == null
                        ? null : res.sections;
                final List<Api.Section> clean = cleanSections(result);
                final boolean incomplete = res != null
                        && (res.incomplete || res.failed);
                final boolean authExpired = res != null
                        && res.authExpired;
                // Hasil belum lengkap tidak disimpan sebagai
                // hasil final: buka lagi = coba lagi.
                if (!clean.isEmpty() && !incomplete) {
                    capCache(SHELF_CACHE, 48);
                    SHELF_CACHE.put(scopedMoodKey(mood), clean);
                }
                Ui.main(() -> {
                    if (myGen != moodGen || currentMood != mood) return;
                    if (clean.isEmpty()) {
                        currentSections = null;
                        moodBody.removeAllViews();
                        moodBody.addView(Ui.empty(host,
                                authExpired
                                        ? "Sesi berakhir. Masuk lagi "
                                                + "lalu coba lagi."
                                        : incomplete
                                                ? "Halaman ini tidak "
                                                        + "bisa dimuat."
                                                : "Belum ada isi di "
                                                        + "halaman ini.",
                                incomplete || authExpired
                                        ? () -> loadMood(mood, true)
                                        : null));
                    } else {
                        currentSections = clean;
                        renderMoodSections();
                    }
                });
            });
        }

        private void renderMoodSections() {
            moodBody.removeAllViews();
            if (currentSections == null) return;
            for (Api.Section s : currentSections) {
                String dropped = droppedNote(s);
                if (Ui.incompleteFlag(s) || !dropped.isEmpty()) {
                    moodBody.addView(Ui.empty(host,
                            (Ui.incompleteFlag(s)
                                    ? "Sebagian isi \"" + nz(s.title)
                                            + "\" belum bisa dimuat. "
                                    : "")
                                    + dropped,
                            Ui.incompleteFlag(s) ? () -> {
                                if (currentMood != null) {
                                    loadMood(currentMood, true);
                                }
                            } : null));
                }
                if (s.items != null && !s.items.isEmpty()) {
                    moodBody.addView(Ui.sectionView(host, s, false));
                }
            }
        }
    }

    private static List<Api.Section> cleanSections(List<Api.Section> in) {
        List<Api.Section> out = new ArrayList<>();
        if (in == null) return out;
        for (Api.Section s : in) {
            if (s == null) continue;
            List<Api.Item> items = new ArrayList<>();
            if (s.items != null) {
                for (Api.Item i : s.items) if (i != null) items.add(i);
            }
            // Rak kosong tapi gagal/belum lengkap tetap
            // dibawa supaya UI bisa jujur + coba lagi,
            // bukan hilang seolah tidak pernah ada.
            if (items.isEmpty() && !s.failed && !s.incomplete
                    && s.droppedCount <= 0) continue;
            Api.Section copy = new Api.Section(
                    s.title, s.subtitle, items);
            // Semua metadata rak dipertahankan: Selengkapnya,
            // video, kelengkapan, kegagalan, item terbuang.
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
            out.add(copy);
        }
        return out;
    }

    // ==================================================================
    // Radio
    // ==================================================================

    /** Gradien 6 kartu Radio mock disetujui Denny
     *  2026-12-30, urut Rilis Baru/Musik yang lagi naik/
     *  Top Indonesia/K-Pop Hits/Santai/Workout,
     *  bawah-kiri -> tengah -> atas-kanan. */
    private static final int[][] TILE_GRADS = {
            {0xFFFF3363, 0xFFFF5335, 0xFFFFB659},
            {0xFF553BF1, 0xFF2441E0, 0xFF5E9BFF},
            {0xFFFC4E29, 0xFFF26318, 0xFFFD9D3F},
            {0xFFD224CE, 0xFF9232EA, 0xFF9F5CFC},
            {0xFF10BD97, 0xFF09A772, 0xFF3BB98F},
            {0xFFFD7C0B, 0xFFF43E3E, 0xFFEA4E6D},
    };

    private static int tileStyleIndex(String tileKey, int index) {
        switch (tileKey == null ? "" : tileKey) {
            case "new": return 0;
            case "trending": return 1;
            case "top": return 2;
            case "kpop": return 3;
            case "chill": return 4;
            case "workout": return 5;
            default: return Math.abs(index) % TILE_GRADS.length;
        }
    }

    private static int tileIconType(String tileKey, int index) {
        switch (tileStyleIndex(tileKey, index)) {
            case 0: return Ui.IconView.SPARKLE;
            case 1: return Ui.IconView.CHART;
            case 2: return Ui.IconView.TOP_SPARKLE;
            case 3: return Ui.IconView.MUSIC_NOTE;
            case 4: return Ui.IconView.CHILL_WAVES;
            default: return Ui.IconView.BOLT;
        }
    }

    private static class RadioPage implements Host.TabPage {
        private final Host host;
        private final Context ctx;
        private final FrameLayout root;
        private final LinearLayout column;
        private final LinearLayout tilesBox;
        private final LinearLayout body;

        private List<Api.Item> tiles;
        private List<Api.Section> shelves;
        private boolean tilesDone = false;
        private boolean shelvesDone = false;
        private boolean shelvesFailed = false;
        private boolean shelvesAuthExpired = false;
        private boolean loaded = false;
        private boolean loading = false;
        private int gen = 0;
        private boolean lastDark;
        private int lastWidth;
        private String lastPhoto;
        private String lastAccount = null;
        private int tileGen = 0;
        private int autoRetryCount = 0;
        private String renderedShelfSig = "";

        RadioPage(Host h) {
            host = h;
            ctx = h.ctx();
            lastDark = h.dark();
            lastWidth = screenW(ctx);
            lastPhoto = nz(h.accountPhoto());

            root = new FrameLayout(ctx);
            root.setBackgroundColor(Ui.palette(h.dark()).bg);
            column = columnOf(ctx);
            column.setPadding(0, 0, 0, bottomPad(h));
            View radioHeader = Ui.header(h, "Radio", null);
            column.addView(radioHeader);
            tilesBox = columnOf(ctx);
            column.addView(tilesBox);
            body = columnOf(ctx);
            body.setAccessibilityLiveRegion(
                    View.ACCESSIBILITY_LIVE_REGION_POLITE);
            column.addView(body);
            ScrollView scroll = scrollOf(ctx, column);
            root.addView(scroll, Ui.matchParent());
            Ui.stickyHeaderButtons(radioHeader);
            h.registerScroll(scroll);
            Ui.pullRefresh(h, scroll, () -> refresh(true));

            body.addView(Ui.loading(h, "Memuat mix untukmu…"));
            // 6 kartu Radio murni lokal: tampil sinkron di
            // frame pertama, tidak antre di pool io yang
            // sibuk memuat Beranda saat aplikasi baru dibuka
            // (oval sudah pindah tapi halaman terasa lama).
            tiles = Api.radioTiles();
            if (tiles != null) {
                tiles.removeIf(i -> i == null);
            }
            tilesDone = tiles != null && !tiles.isEmpty();
            renderTiles();
        }

        @Override public View view() { return root; }

        @Override
        public void onShow() {
            String acc = nz(host.accountKey());
            if (lastAccount != null && !acc.equals(lastAccount)) {
                // Tile/rak akun lama langsung dibersihkan
                // dari layar, tidak menunggu muatan baru.
                gen++;
                tileGen++;
                loaded = false;
                loading = false;
                tiles = null;
                shelves = null;
                tilesDone = false;
                shelvesDone = false;
                shelvesFailed = false;
                autoRetryCount = 0;
                renderedShelfSig = "";
                tilesBox.removeAllViews();
                body.removeAllViews();
                body.addView(Ui.loading(host,
                        "Memuat mix untukmu\u2026"));
                Api.invalidatePageCache("radio");
            }
            lastAccount = acc;
            boolean darkChanged = host.dark() != lastDark;
            boolean widthChanged = screenW(ctx) != lastWidth;
            if (darkChanged || widthChanged) {
                lastDark = host.dark();
                lastWidth = screenW(ctx);
                root.setBackgroundColor(Ui.palette(host.dark()).bg);
                replaceHeader();
                if (tiles != null) renderTiles();
                if (shelves != null) renderShelves();
            } else if (!nz(host.accountPhoto()).equals(lastPhoto)) {
                replaceHeader();
            }
            if (!loaded && !loading) load();
        }

        @Override
        public void refresh(boolean force) {
            if (force) {
                gen++;
                loading = false;
                loaded = false;
                autoRetryCount = 0;
                Api.invalidatePageCache("radio");
            }
            if (loading) return;
            if (loaded && !force) return;
            load();
        }

        private void replaceHeader() {
            lastPhoto = nz(host.accountPhoto());
            column.removeViewAt(0);
            View header = Ui.header(host, "Radio", null);
            column.addView(header, 0);
            Ui.stickyHeaderButtons(header);
        }

        private void load() {
            loading = true;
            final int myGen = ++gen;
            if (tiles == null || tiles.isEmpty()) {
                tiles = Api.radioTiles();
                if (tiles != null) tiles.removeIf(i -> i == null);
                tilesDone = tiles != null && !tiles.isEmpty();
                renderTiles();
            }
            shelvesDone = false;
            shelvesFailed = false;
            shelvesAuthExpired = false;
            if (!loaded && (shelves == null || shelves.isEmpty())) {
                body.removeAllViews();
                body.addView(Ui.loading(host, "Memuat mix untukmu…"));
            }
            Ui.io(() -> Api.radioShelvesProgressiveResult(
                    (res, done) -> {
                final List<Api.Section> clean = cleanSections(
                        res == null ? null : res.sections);
                final boolean failed = done && res != null
                        && (res.failed || res.incomplete);
                final boolean authExpired = done && res != null
                        && res.authExpired;
                Ui.main(() -> {
                    if (!done) {
                        // Isi sebagian langsung tampil;
                        // spinner hanya sampai rak pertama.
                        if (myGen == gen && !clean.isEmpty()) {
                            shelves = clean;
                            renderShelves();
                        }
                        return;
                    }
                    if (myGen != gen) return;
                    shelves = clean;
                    shelvesDone = true;
                    shelvesFailed = failed;
                    shelvesAuthExpired = authExpired;
                    renderShelves();
                    finishLoad(myGen);
                    // Artwork mix menyusul: rak tampil dulu,
                    // lalu cover diperbarui DI TEMPAT. Render
                    // ulang penuh membuat semua cover berkedip
                    // placeholder; di sini bitmap lama tetap
                    // tampil sampai bitmap baru siap.
                    // Artwork tambahan jangan bakar data
                    // saat offline/hemat data seluler.
                    if (AudioFx.isOfflineMode(ctx)
                            || AudioFx.dataSaverOnMobile(ctx)) {
                        return;
                    }
                    Ui.io(() -> {
                        boolean changed = Api.fillRadioArtwork(clean);
                        if (changed) {
                            Ui.main(() -> {
                                if (myGen == gen && shelves == clean) {
                                    updateShelfArtwork(clean);
                                }
                            });
                        }
                    });
                });
            }));
        }

        private void finishLoad(int myGen) {
            if (myGen != gen || !tilesDone || !shelvesDone) return;
            loading = false;
            boolean hasTiles = tiles != null && !tiles.isEmpty();
            boolean hasShelves = shelves != null && !shelves.isEmpty();
            // Berhasil sebagian bukan final: bagian yang
            // gagal dicoba lagi saat tab dibuka kembali.
            loaded = hasTiles && !shelvesFailed;
            if (!shelvesFailed) autoRetryCount = 0;
            // Kartu/rak sudah dirender saat tiba; render
            // ulang penuh di sini membuat halaman pertama
            // Radio dibangun berkali-kali.
            if (!hasShelves) renderShelves();
            if (shelvesFailed && hasShelves
                    && autoRetryCount < 2) {
                // Isi yang sudah ada tetap tampil; sumber
                // yang gagal dicoba lagi otomatis di latar
                // tanpa error berulang di tiap section.
                // Hasil incomplete tidak masuk cache final,
                // jadi retry benar-benar memuat ulang.
                autoRetryCount++;
                long delay = autoRetryCount == 1 ? 5000 : 15000;
                body.postDelayed(() -> {
                    if (myGen == gen && !loading && shelvesFailed
                            && root.isAttachedToWindow()) {
                        load();
                    }
                }, delay);
            }
            if (!hasTiles && !hasShelves) {
                body.removeAllViews();
                body.addView(Ui.empty(host,
                        shelvesAuthExpired
                                ? "Sesi berakhir. Masuk lagi "
                                        + "untuk melihat Radio."
                                : "Mix Radio tidak bisa dimuat. "
                                        + "Periksa koneksi internetmu.",
                        () -> refresh(true)));
            }
        }

        /** v1.6.7: 6 kartu sama besar semua, 3x2 di HP;
         *  kolom bertambah di layar lebar. */
        private void renderTiles() {
            tilesBox.removeAllViews();
            if (tiles == null || tiles.isEmpty()) {
                if (tilesDone && shelvesDone
                        && shelves != null && !shelves.isEmpty()) {
                    tilesBox.addView(Ui.empty(host,
                            "Kartu Radio belum bisa dimuat.",
                            () -> refresh(true)));
                }
                return;
            }
            int cols = columnsFor(ctx, root, 3);
            int pad = Ui.dp(ctx, 20);
            int gap = Ui.dp(ctx, 12);
            int tileW = (contentW(ctx, root) - pad * 2
                    - gap * (cols - 1)) / cols;
            int tileH = Math.round(tileW * 1.30f);
            for (int i = 0; i < tiles.size(); i += cols) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(pad, 0, pad, 0);
                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, tileH);
                rowLp.topMargin = Ui.dp(ctx, i == 0 ? 14 : 12);
                row.setLayoutParams(rowLp);
                for (int c = 0; c < cols && i + c < tiles.size(); c++) {
                    LinearLayout.LayoutParams lp =
                            new LinearLayout.LayoutParams(tileW, tileH);
                    if (c > 0) lp.leftMargin = gap;
                    row.addView(radioTile(tiles.get(i + c), tileW, i + c), lp);
                }
                tilesBox.addView(row);
            }
        }

        /** Label tile mengikuti bahasa aplikasi (tileKey),
         *  bukan bahasa konten. */
        private String tileLabel(Api.Item item) {
            switch (nz(item.tileKey)) {
                case "new": return Lang.t(ctx, "Rilis Baru");
                case "trending":
                    return Lang.t(ctx, "Musik yang lagi naik");
                case "top": return Lang.t(ctx, "Top Indonesia");
                case "kpop": return Lang.t(ctx, "K-Pop Hits");
                case "chill": return Lang.t(ctx, "Santai");
                case "workout": return Lang.t(ctx, "Workout");
                default:
                    return nz(item.title).isEmpty()
                            ? "Radio" : item.title;
            }
        }

        private String tileSubtitle(Api.Item item) {
            switch (nz(item.tileKey)) {
                case "new":
                    return Lang.t(ctx, "Lagu baru tiap hari");
                case "trending":
                    return Lang.t(ctx, "Sedang tren");
                case "top":
                    return Lang.t(ctx, "50 teratas");
                case "kpop":
                    return Lang.t(ctx, "Update tiap hari");
                case "chill":
                    return Lang.t(ctx, "Chill & akustik");
                case "workout":
                    return Lang.t(ctx, "Energi penuh");
                default: return nz(item.subtitle);
            }
        }

        private View radioTile(final Api.Item item, int tileW, int index) {
            final String label = tileLabel(item);
            final String subtitle = tileSubtitle(item);
            ClipFrame tile = new ClipFrame(ctx, 20);
            int[] grad = TILE_GRADS[
                    tileStyleIndex(item.tileKey, index)];
            GradientDrawable bg = new GradientDrawable(
                    GradientDrawable.Orientation.BL_TR, grad);
            bg.setCornerRadius(Ui.dp(ctx, 20));
            tile.setBackground(bg);
            tile.setElevation(0f); // tanpa bayangan sudut
            Ui.rippleWhite(tile, 20);
            tile.setClickable(true);
            Ui.a11y(tile, label
                    + (subtitle.isEmpty() ? "" : ", " + subtitle),
                    null);

            // Dekorasi mock: cakram pucat terpotong kanan
            // atas, pita gelombang tembus pandang, titik/
            // kilau kecil. Tanpa bayangan/vignette sudut.
            View deco = new View(ctx) {
                @Override protected void onDraw(Canvas canvas) {
                    super.onDraw(canvas);
                    Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    float w = getWidth(), h = getHeight();
                    paint.setColor(0x24FFFFFF);
                    canvas.drawCircle(w * 0.88f, h * 0.13f,
                            w * 0.42f, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeCap(Paint.Cap.ROUND);
                    for (int i = 0; i < 3; i++) {
                        paint.setColor(i == 1
                                ? 0x1FFFFFFF : 0x14FFFFFF);
                        paint.setStrokeWidth(h * 0.055f);
                        float y = h * (0.34f + i * 0.17f);
                        android.graphics.Path wave =
                                new android.graphics.Path();
                        wave.moveTo(-w * 0.05f, y);
                        wave.cubicTo(w * 0.30f, y - h * 0.05f,
                                w * 0.55f, y + h * 0.05f,
                                w * 1.05f, y - h * 0.02f);
                        canvas.drawPath(wave, paint);
                    }
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(0x55FFFFFF);
                    canvas.drawCircle(w * 0.82f, h * 0.42f,
                            Ui.dp(ctx, 1.6f), paint);
                    canvas.drawCircle(w * 0.68f, h * 0.62f,
                            Ui.dp(ctx, 1.2f), paint);
                    canvas.drawCircle(w * 0.90f, h * 0.72f,
                            Ui.dp(ctx, 1.4f), paint);
                }
            };
            tile.addView(deco, Ui.matchParent());

            // Ikon beda tiap kartu, kotak 30x30dp sama semua
            // (sedang, tidak terlalu besar/kecil), langsung
            // di atas gradasi tanpa kaca/gelembung.
            Ui.IconView icon = new Ui.IconView(ctx,
                    tileIconType(item.tileKey, index));
            icon.setIconColor(0xFFFFFFFF);
            icon.setStrokeUnits(2.4f);
            FrameLayout.LayoutParams iconLp =
                    new FrameLayout.LayoutParams(
                            Ui.dp(ctx, 30), Ui.dp(ctx, 30));
            iconLp.gravity = Gravity.TOP | Gravity.START;
            iconLp.leftMargin = Ui.dp(ctx, 12);
            iconLp.topMargin = Ui.dp(ctx, 12);
            tile.addView(icon, iconLp);

            LinearLayout meta = new LinearLayout(ctx);
            meta.setOrientation(LinearLayout.VERTICAL);
            TextView labelView = Ui.text(ctx, label, 16, true, Color.WHITE);
            labelView.setMaxLines(2);
            labelView.setEllipsize(TextUtils.TruncateAt.END);
            labelView.setLineSpacing(0, 1.05f);
            meta.addView(labelView);
            if (!subtitle.isEmpty()) {
                TextView sub = Ui.text(ctx, subtitle, 11, false,
                        Color.WHITE);
                sub.setMaxLines(1);
                sub.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams subLp =
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                subLp.topMargin = Ui.dp(ctx, 2);
                meta.addView(sub, subLp);
            }
            FrameLayout.LayoutParams metaLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            metaLp.gravity = Gravity.BOTTOM | Gravity.START;
            metaLp.leftMargin = Ui.dp(ctx, 12);
            metaLp.rightMargin = Ui.dp(ctx, 10);
            metaLp.bottomMargin = Ui.dp(ctx, 12);
            tile.addView(meta, metaLp);

            // Klik: cari lagu segar hari ini lalu putar;
            // fallback berlapis di Api.radioDailySongs.
            tile.setOnClickListener(v -> {
                if (AudioFx.isOfflineMode(ctx)) {
                    host.toast("Mode offline aktif: Radio butuh "
                            + "internet, putar lagu unduhan");
                    return;
                }
                final int myTileGen = ++tileGen;
                InnerTube.Song before = PlayerService.currentSong();
                final String beforeId = before == null
                        ? "" : nz(before.videoId);
                Ui.io(() -> {
                    Api.GridResult grid =
                            Api.radioDailySongsResult(item);
                    List<Api.Item> found = grid == null
                            ? null : grid.items;
                    List<InnerTube.Song> songs = new ArrayList<>();
                    java.util.Set<String> seen =
                            new java.util.HashSet<>();
                    int dropped = 0;
                    if (found != null) {
                        for (Api.Item c : found) {
                            if (c == null
                                    || nz(c.videoId).isEmpty()) {
                                dropped++;
                                continue;
                            }
                            if (seen.add(c.videoId)) {
                                songs.add(c.toSong());
                            }
                        }
                    }
                    final int droppedCount = dropped;
                    final boolean incomplete = grid != null
                            && (grid.incomplete || grid.failed);
                    Ui.main(() -> {
                        if (myTileGen != tileGen) return;
                        InnerTube.Song now =
                                PlayerService.currentSong();
                        String nowId = now == null
                                ? "" : nz(now.videoId);
                        if (!nowId.equals(beforeId)) {
                            host.toast(label + " dibatalkan "
                                    + "karena lagu lain dipilih");
                            return;
                        }
                        if (songs.isEmpty()) {
                            host.toast(incomplete
                                    ? "Tidak bisa memuat, "
                                            + "periksa koneksi"
                                    : "Belum ada lagu untuk "
                                            + label + " saat ini");
                        } else {
                            if (droppedCount > 0) {
                                host.toast(droppedCount
                                        + " item tidak bisa "
                                        + "ditampilkan");
                            }
                            host.playSongs(songs, 0);
                        }
                    });
                });
            });
            return tile;
        }

        private String shelfSig(List<Api.Section> list) {
            StringBuilder sb = new StringBuilder();
            if (list != null) {
                for (Api.Section sec : list) {
                    sb.append(nz(sec.title)).append('#');
                    if (sec.items != null) {
                        for (Api.Item i : sec.items) {
                            sb.append(nz(i.browseId)).append('/')
                                    .append(nz(i.videoId)).append('/')
                                    .append(nz(i.title)).append(';');
                        }
                    }
                }
            }
            return sb.toString();
        }

        /** Perbarui cover rak yang sudah tampil tanpa
         *  membangun ulang view-nya (tanpa kedip). */
        private void updateShelfArtwork(List<Api.Section> list) {
            if (list == null) return;
            if (!shelfSig(list).equals(renderedShelfSig)) {
                renderShelves();
                return;
            }
            List<ImageView> covers = new ArrayList<>();
            collectCovers(body, covers);
            int idx = 0;
            for (Api.Section sec : list) {
                if (sec.items == null) continue;
                for (Api.Item item : sec.items) {
                    if (idx >= covers.size()) return;
                    ImageView cover = covers.get(idx++);
                    if (!nz(item.thumbnail).isEmpty()) {
                        // Ukuran sama dengan itemCard 158dp:
                        // cache Img kena sinkron bila sudah ada.
                        Img.load(cover, item.thumbnail, 316);
                    }
                }
            }
        }

        private void collectCovers(View v, List<ImageView> out) {
            if (v instanceof Ui.RoundImage) {
                out.add((ImageView) v);
                return;
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    collectCovers(g.getChildAt(i), out);
                }
            }
        }

        /** Mix shelves as card shelves with official artwork. */
        private void renderShelves() {
            body.removeAllViews();
            if (!shelvesDone
                    && (shelves == null || shelves.isEmpty())) {
                body.addView(Ui.loading(host,
                        "Memuat mix untukmu\u2026"));
                return;
            }
            if (shelves == null || shelves.isEmpty()) {
                boolean hasTiles = tiles != null && !tiles.isEmpty();
                if (hasTiles) {
                    body.addView(Ui.empty(host,
                            shelvesAuthExpired
                                    ? "Sesi berakhir. Masuk lagi "
                                            + "untuk melihat mix Radio."
                                    : shelvesFailed
                                            ? "Mix Radio belum bisa "
                                                    + "dimuat. Periksa "
                                                    + "koneksi lalu "
                                                    + "coba lagi."
                                            : "Belum ada mix Radio "
                                                    + "saat ini.",
                            shelvesFailed || shelvesAuthExpired
                                    ? () -> refresh(true) : null));
                }
                // both empty: finishLoad shows empty + retry
                return;
            }
            renderedShelfSig = shelfSig(shelves);
            for (Api.Section s : shelves) {
                boolean hasItems = s.items != null
                        && !s.items.isEmpty();
                String dropped = droppedNote(s);
                // Section yang isinya sudah ada tidak
                // diberi error berulang; retry otomatis
                // berjalan di latar.
                if (!hasItems
                        && (Ui.incompleteFlag(s)
                        || !dropped.isEmpty())) {
                    body.addView(Ui.empty(host,
                            (Ui.incompleteFlag(s)
                                    ? "Sebagian mix belum bisa "
                                            + "dimuat. " : "")
                                    + dropped,
                            Ui.incompleteFlag(s)
                                    ? () -> refresh(true) : null));
                }
                if (hasItems) {
                    body.addView(Ui.sectionView(host, s, true));
                }
            }
        }
    }
}
