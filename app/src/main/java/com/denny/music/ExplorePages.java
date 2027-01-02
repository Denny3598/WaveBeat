package com.denny.music;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Halaman Eksplorasi Beranda (Denny, 2026-12-28): overlay di
 * dalam tab Beranda supaya dock + mini player tetap seperti
 * mock. Isi: semua kartu section Beranda (simbol ›), Rilis
 * baru, Tangga lagu, Jenis musik & suasana + halaman tombol
 * suasana/genre. Section persis YouTube Music.
 */
public final class ExplorePages {

    private final Host host;
    private final Context ctx;
    private final FrameLayout overlay;
    // Lapisan redup di atas halaman lama, di bawah
    // halaman yang meluncur masuk (Beta v1.29.32).
    private final View dim;
    // Isi halaman di bawah overlay (Beranda/Detail)
    // saat overlay dibuat: bergeser 25% + meredup
    // selagi halaman pertama meluncur masuk.
    private final List<View> underViews = new ArrayList<>();
    private int exiting = 0;
    private final List<View> stack = new ArrayList<>();
    private int gen = 0;
    // Generasi muatan per halaman: hasil lama halaman yang
    // sama tidak menimpa hasil coba-lagi yang lebih baru,
    // tanpa membuang hasil halaman induk (alive()).
    private final java.util.Map<View, Integer> loadGen =
            new java.util.WeakHashMap<>();
    private int nextLoadGen(View body) {
        int g = loadGen.containsKey(body) ? loadGen.get(body) + 1 : 1;
        loadGen.put(body, g);
        return g;
    }
    private boolean currentLoad(View body, int g) {
        Integer cur = loadGen.get(body);
        return alive(body) && cur != null && cur == g;
    }

    public interface StackListener {
        void onStackChanged(boolean empty);
    }

    private StackListener stackListener;

    public void setStackListener(StackListener l) {
        stackListener = l;
    }

    private void notifyStack() {
        if (stackListener != null) {
            try {
                stackListener.onStackChanged(stack.isEmpty());
            } catch (Throwable ignored) {}
        }
    }

    public ExplorePages(Host host, FrameLayout parent) {
        this.host = host;
        this.ctx = host.ctx();
        for (int i = 0; i < parent.getChildCount(); i++) {
            underViews.add(parent.getChildAt(i));
        }
        overlay = new FrameLayout(ctx);
        // Transparan: halaman lama terlihat bergeser +
        // meredup di sisi kiri selagi halaman baru
        // meluncur; latar opak ada di halaman itu sendiri.
        overlay.setVisibility(View.GONE);
        dim = Ui.pageDim(ctx);
        overlay.addView(dim, Ui.matchParent());
        parent.addView(overlay, Ui.matchParent());
    }

    private String nz(String s) { return s == null ? "" : s; }

    private int screenW() {
        int w = overlay == null ? 0 : overlay.getWidth();
        return w > 0 ? w
                : ctx.getResources().getDisplayMetrics().widthPixels;
    }

    /** Overlay view (untuk backdrop frosted bar di shell). */
    public View overlayView() { return overlay; }

    public boolean isOpen() {
        return !stack.isEmpty()
                && overlay.getVisibility() == View.VISIBLE
                && overlay.isShown();
    }

    public boolean handleBack() {
        // Halaman Eksplorasi yang sedang tersembunyi (tab
        // lain aktif / overlay tidak tampil) tidak boleh
        // menelan tombol kembali.
        if (!isOpen()) {
            // Halaman terakhir sedang meluncur keluar:
            // kembali ditelan sampai luncuran selesai.
            return exiting > 0
                    && overlay.getVisibility() == View.VISIBLE
                    && overlay.isShown();
        }
        pop();
        return true;
    }

    /** Masihkah body ini bagian dari halaman yang terbuka?
     *  Menggantikan generasi bersama yang membuang hasil
     *  halaman induk begitu halaman anak dibuka/ditutup. */
    private boolean alive(View body) {
        if (body == null || !isOpen()) return false;
        View cur = body;
        while (cur != null) {
            if (cur == overlay) return true;
            cur = cur.getParent() instanceof View
                    ? (View) cur.getParent() : null;
        }
        return false;
    }

    // ---- page stack ----------------------------------------------------

    private LinearLayout pushPage(String title, String subtitle) {
        Ui.P p = Ui.palette(host.dark());
        FrameLayout page = new FrameLayout(ctx);
        page.setBackgroundColor(p.bg);
        ScrollView scroll = new Ui.StickyScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, 0, Ui.dp(ctx, 170) + host.insetBottom());
        scroll.addView(col, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(scroll, Ui.matchParent());
        host.registerScroll(scroll);

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(Ui.dp(ctx, 20), host.insetTop() + Ui.dp(ctx, 14),
                Ui.dp(ctx, 20), Ui.dp(ctx, 4));
        View back = Ui.topGlassCircle(host,
                Ui.IconView.CHEVRON_LEFT, v -> pop(),
                Ui.TAB_HEADER_CIRCLE_DP);
        Ui.a11y(back, "Kembali", null);
        head.addView(back);
        TextView t = Ui.text(ctx, title, 32, true, p.text);
        t.setTag(Ui.STICKY_SCROLL_AWAY_TAG);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = Ui.dp(ctx, 14);
        head.addView(t, tlp);
        if (!nz(subtitle).isEmpty()) {
            TextView sub = Ui.text(ctx, subtitle, 14, false, p.muted);
            sub.setTag(Ui.STICKY_SCROLL_AWAY_TAG);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = Ui.dp(ctx, 4);
            head.addView(sub, slp);
        }
        col.addView(head);
        Ui.stickyHeaderButtons(head);

        View under = stack.isEmpty() ? null
                : stack.get(stack.size() - 1);
        overlay.addView(page, Ui.matchParent());
        overlay.setVisibility(View.VISIBLE);
        stack.add(page);
        notifyStack();
        // Masuk seperti subhalaman Pengaturan (Beta
        // v1.29.32): dari kanan penuh 320ms, halaman lama
        // bergeser 25% ke kiri + meredup -- halaman
        // pertama di atas isi Beranda/Detail (redup lewat
        // lapisan dim, alpha lapisan latar lama tidak
        // diubah), halaman berikutnya di atas halaman
        // sebelumnya (alpha-nya sendiri).
        if (under == null) {
            Ui.pageEnter(ctx, page, dim, null,
                    underViews.toArray(new View[0]));
        } else {
            Ui.pageEnter(ctx, page, null, null, under);
        }
        return col;
    }

    private void pop() {
        if (stack.isEmpty()) return;
        gen++; // buang hasil muatan halaman yang ditutup
        View page = stack.remove(stack.size() - 1);
        notifyStack();
        // Halaman yang sedang keluar tidak boleh menelan
        // ketukan/fokus halaman di bawahnya.
        page.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        Ui.disableTouchRecursive(page);
        exiting++;
        Runnable end = () -> {
            exiting--;
            overlay.removeView(page);
            if (stack.isEmpty() && exiting == 0) {
                overlay.setVisibility(View.GONE);
            }
        };
        // Kembali terbalik persis: keluar ke kanan penuh,
        // halaman lama kembali dari geseran/redup.
        if (stack.isEmpty()) {
            Ui.pageExit(ctx, page, dim, end,
                    underViews.toArray(new View[0]));
        } else {
            Ui.pageExit(ctx, page, null, end,
                    stack.get(stack.size() - 1));
        }
    }

    /** Normalisasi judul rak lintas bahasa konten: huruf
     *  kecil, diakritik dilipat, NBSP jadi spasi. */
    static String normTitle(String t) {
        String n = java.text.Normalizer.normalize(nzStatic(t),
                java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{Mn}+", "")
                .replace('\u00A0', ' ')
                .toLowerCase(java.util.Locale.ROOT).trim();
        return n;
    }
    private static String nzStatic(String s) {
        return s == null ? "" : s;
    }
    static boolean titleHas(String title, String... needles) {
        String n = normTitle(title);
        for (String needle : needles) {
            if (n.contains(normTitle(needle))) return true;
        }
        return false;
    }
    /** Rak artis teratas Tangga lagu dalam bahasa konten
     *  yang didukung (bukan hanya Indonesia). */
    static boolean isTopArtistsShelf(Api.Section s) {
        if (s == null) return false;
        if (titleHas(s.title, "artis teratas", "top artists",
                "artistas principales", "artistas em alta",
                "top-kunstler", "top kunstler",
                "artistes populaires", "meilleurs artistes",
                "artisti principali", "en iyi sanatcilar",
                "top artiesten")) return true;
        // Cadangan struktural: semua item artis berperingkat.
        if (s.items == null || s.items.isEmpty()) return false;
        for (Api.Item i : s.items) {
            if (i == null || !"artist".equals(nzStatic(i.kind))
                    || nzStatic(i.rank).isEmpty()) return false;
        }
        return true;
    }
    static boolean isAlbumSingleShelf(Api.Section s) {
        return s != null && titleHas(s.title,
                "album & single", "albums & singles",
                "album dan single", "albumes y sencillos",
                "albuns e singles", "alben und singles",
                "albums et singles", "album e singoli",
                "albumler ve single", "albums en singles");
    }

    private LinearLayout bodyOf(LinearLayout col) {
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        col.addView(body);
        return body;
    }

    // ---- semua kartu section ------------------------------------------

    /** Halaman semua kartu dari simbol › section Beranda.
     *  Denny: jangan terbatas -- bila server punya halaman
     *  Selengkapnya, ambil grid aslinya (digabung dengan
     *  kartu section, tanpa duplikat); bila tidak, tampilkan
     *  semua kartu section apa adanya (tidak dipotong lagi). */
    public void openSectionAll(Api.Section section) {
        if (section == null) return;
        if (!nz(section.moreBrowseId).isEmpty()) {
            openMoreAll(section);
            return;
        }
        LinearLayout col = pushPage(nz(section.title),
                nz(section.subtitle));
        LinearLayout body = bodyOf(col);
        renderAllCards(body, section.items, section.videoShelf);
        fillTileCovers(body, section);
    }

    /** Cover tile kategori menyusul, lalu kartu digambar ulang. */
    private void fillTileCovers(LinearLayout body,
                                Api.Section section) {
        if (AudioFx.isOfflineMode(ctx)
                || AudioFx.dataSaverOnMobile(ctx)) return;
        List<Api.Section> one = new ArrayList<>();
        one.add(section);
        Ui.io(() -> {
            if (Api.fillTileArtwork(one)) {
                Ui.main(() -> {
                    if (!alive(body)) return;
                    body.removeAllViews();
                    renderAllCards(body, section.items,
                            section.videoShelf);
                });
            }
        });
    }

    /** Gabung kartu section + grid Selengkapnya server. */
    private List<Api.Item> mergedAll(Api.Section section,
                                     List<Api.Item> fetched) {
        List<Api.Item> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<List<Api.Item>> both = new ArrayList<>();
        both.add(fetched);
        both.add(section.items);
        for (List<Api.Item> list : both) {
            if (list == null) continue;
            for (Api.Item i : list) {
                if (i == null || nz(i.title).isEmpty()) continue;
                if (!section.videoShelf && Api.isVideoSong(i)) {
                    continue;
                }
                // Identitas lengkap: browseId sama dengan
                // params/pageType beda adalah item beda;
                // pemisah di judul tidak bisa menyuntik
                // kunci item lain (panjang ikut dikunci).
                String id;
                if (!nz(i.browseId).isEmpty()) {
                    id = "b\u0001" + i.browseId + "\u0001"
                            + nz(i.params) + "\u0001" + nz(i.pageType)
                            + "\u0001" + nz(i.videoId);
                } else if (!nz(i.videoId).isEmpty()) {
                    id = "v\u0001" + i.videoId + "\u0001"
                            + nz(i.setVideoId);
                } else {
                    String t = normTitle(i.title);
                    String a = normTitle(i.artist);
                    String al = normTitle(i.album);
                    id = "t\u0001" + t.length() + ":" + t
                            + "\u0001" + a.length() + ":" + a
                            + "\u0001" + al;
                }
                if (seen.add(id)) out.add(i);
            }
        }
        return out;
    }

    /** Semua kartu Selengkapnya (grid YT Music). Bila grid
     *  gagal/kosong/belum lengkap, kartu awal section tetap
     *  tampil disertai keterangan gagal + coba lagi -- tidak
     *  diam-diam dianggap sudah semuanya. */
    private void openMoreAll(Api.Section section) {
        LinearLayout col = pushPage(nz(section.title),
                nz(section.subtitle));
        LinearLayout body = bodyOf(col);
        if (nz(section.moreBrowseId).isEmpty()) {
            renderAllCards(body, section.items, section.videoShelf);
            return;
        }
        loadMoreAll(body, section);
    }

    private void loadMoreAll(LinearLayout body,
                             Api.Section section) {
        if (AudioFx.isOfflineMode(ctx)) {
            body.removeAllViews();
            body.addView(loadFailure(
                    "Mode offline aktif. Kartu yang sudah "
                            + "dimuat tetap tampil di bawah.",
                    () -> loadMoreAll(body, section)));
            renderAllCards(body, section.items, section.videoShelf);
            return;
        }
        final int g = nextLoadGen(body);
        body.removeAllViews();
        // Kartu yang sudah diketahui tampil seketika;
        // kelengkapan grid menyusul di belakang, bukan
        // halaman kosong loading/Coba lagi palsu.
        if (section.items != null
                && !section.items.isEmpty()) {
            renderAllCards(body, section.items,
                    section.videoShelf);
        } else {
            body.addView(Ui.loading(host, "Memuat…"));
        }
        final long[] lastPaint = {0L};
        Ui.io(() -> {
            Api.GridResult result = Api.browseGridProgressive(
                    section.moreBrowseId, section.moreParams,
                    items -> {
                        long now = System.currentTimeMillis();
                        if (now - lastPaint[0] < 700) return;
                        lastPaint[0] = now;
                        List<Api.Item> merged =
                                mergedAll(section, items);
                        Ui.main(() -> {
                            if (!currentLoad(body, g)) return;
                            body.removeAllViews();
                            renderAllCards(body, merged,
                                    section.videoShelf);
                        });
                    });
            Ui.main(() -> {
                if (!currentLoad(body, g)) return;
                body.removeAllViews();
                int dropped = Math.max(0, result.droppedCount)
                        + Math.max(0, section.droppedCount);
                if (result.incomplete || result.failed
                        || Ui.incompleteFlag(section)
                        || dropped > 0) {
                    body.addView(loadFailure(
                            dropped > 0
                                    ? dropped + " kartu belum bisa "
                                            + "ditampilkan. Yang tampil "
                                            + "belum tentu semuanya."
                                    : "Sebagian kartu belum bisa dimuat. "
                                            + "Yang tampil di bawah ini "
                                            + "belum tentu semuanya.",
                            () -> {
                                Api.invalidatePageCache("grid|" + nz(section.moreBrowseId));
                                loadMoreAll(body, section);
                            }));
                }
                renderAllCards(body,
                        mergedAll(section, result.items),
                        section.videoShelf);
            });
            if (!AudioFx.dataSaverOnMobile(ctx)) {
                Api.Section wrap = new Api.Section();
                wrap.items = mergedAll(section, result.items);
                List<Api.Section> one = new ArrayList<>();
                one.add(wrap);
                if (Api.fillTileArtwork(one)) {
                    section.items = wrap.items;
                    Ui.main(() -> {
                        if (!currentLoad(body, g)) return;
                        body.removeAllViews();
                        renderAllCards(body, wrap.items,
                                section.videoShelf);
                    });
                }
            }
        });
    }

    /** Keterangan gagal muat + ketuk untuk coba lagi. */
    private View loadFailure(String label, Runnable retry) {
        Ui.P p = Ui.palette(host.dark());
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setPadding(Ui.dp(ctx, 24), Ui.dp(ctx, 20),
                Ui.dp(ctx, 24), Ui.dp(ctx, 4));
        TextView t = Ui.text(ctx, label, 15, false, p.muted);
        t.setGravity(Gravity.CENTER);
        col.addView(t);
        TextView btn = Ui.text(ctx, "Coba lagi", 15, true,
                Ui.ACCENT);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(Ui.dp(ctx, 18), Ui.dp(ctx, 12),
                Ui.dp(ctx, 18), Ui.dp(ctx, 12));
        btn.setMinHeight(Ui.dp(ctx, 48));
        Ui.a11y(btn, "Coba lagi", null);
        Ui.ripple(btn, 999, host.dark());
        final boolean[] fired = {false};
        btn.setOnClickListener(v -> {
            if (fired[0]) return;
            fired[0] = true;
            btn.setEnabled(false);
            retry.run();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(ctx, 6);
        col.addView(btn, lp);
        return col;
    }

    /** Grid 2 kolom semua kartu; section lagu jadi baris lagu. */
    private void renderAllCards(LinearLayout body, List<Api.Item> items,
                                boolean videoShelf) {
        Ui.P p = Ui.palette(host.dark());
        if (items == null || items.isEmpty()) {
            body.addView(Ui.empty(host, "Tidak ada isi.", null));
            return;
        }
        long songs = 0;
        for (Api.Item i : items) if (Ui.isSongItem(i)) songs++;
        if (!videoShelf && songs == items.size()) {
            List<Api.Item> songItems = new ArrayList<>(items);
            for (Api.Item i : songItems) {
                body.addView(Ui.songRow(host, i, songItems, true));
            }
            return;
        }
        // Campuran: semua item tampil sebagai kartu; kartu
        // lagu tetap memutar dengan konteks antrean lagu
        // section ini, item lain membuka halamannya.
        final List<Api.Item> queue = new ArrayList<>();
        for (Api.Item i : items) if (Ui.isSongItem(i)) queue.add(i);
        int pad = Ui.dp(ctx, 20);
        int gap = Ui.dp(ctx, 14);
        int cardW = (screenW() - pad * 2 - gap) / 2;
        int cardWDp = Math.round(cardW
                / ctx.getResources().getDisplayMetrics().density);
        for (int i = 0; i < items.size(); i += 2) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(pad, 0, pad, 0);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = Ui.dp(ctx, i == 0 ? 18 : 22);
            row.setLayoutParams(rowLp);
            for (int c = 0; c < 2 && i + c < items.size(); c++) {
                Api.Item item = items.get(i + c);
                View card = Ui.itemCard(host, item,
                        "artist".equals(item.kind), cardWDp);
                if (videoShelf) {
                    card.setOnClickListener(v ->
                            host.playVideoAsAudio(item));
                    // Menu lagu versi video dicabut, menu
                    // rilisan Album/Single/EP dipertahankan.
                    if (!Ui.isReleaseItem(item)) {
                        card.setOnLongClickListener(null);
                        card.setLongClickable(false);
                    }
                } else if (Ui.isSongItem(item)) {
                    card.setOnClickListener(v ->
                            host.playItem(item, queue));
                }
                LinearLayout.LayoutParams clp =
                        (LinearLayout.LayoutParams) card.getLayoutParams();
                if (c > 0) clp.leftMargin = gap;
                row.addView(card);
            }
            body.addView(row);
        }
        TextView end = Ui.text(ctx, "", 12, false, p.muted);
        body.addView(end);
    }

    // ---- kartu Eksplorasi Beranda --------------------------------------

    /** Section Eksplorasi paling bawah Beranda, 3 kartu. */
    public View explorationSection() {
        Ui.P p = Ui.palette(host.dark());
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wrapLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        wrapLp.topMargin = Ui.dp(ctx, 26);
        wrap.setLayoutParams(wrapLp);

        TextView title = Ui.text(ctx, "Eksplorasi", 22, true, p.text);
        title.setPadding(Ui.dp(ctx, 20), 0, Ui.dp(ctx, 20), Ui.dp(ctx, 12));
        wrap.addView(title);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(ctx, 20), 0, Ui.dp(ctx, 20), 0);
        int gap = Ui.dp(ctx, 12);
        int cardW = (screenW() - Ui.dp(ctx, 40) - gap * 2) / 3;
        int cardH = Math.round(cardW * 1.32f);
        row.addView(exploreCard("Rilis\nbaru", Ui.IconView.DISC,
                Ui.ACCENT, cardW, cardH, this::openNewReleases));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                cardW, cardH);
        lp2.leftMargin = gap;
        row.addView(exploreCard("Tangga\nlagu", Ui.IconView.CHART,
                host.dark() ? 0xFFB388FF : 0xFF5E17B8, cardW, cardH, this::openCharts), lp2);
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(
                cardW, cardH);
        lp3.leftMargin = gap;
        row.addView(exploreCard("Jenis\nmusik", Ui.IconView.SMILE,
                host.dark() ? 0xFF4DD0E1 : 0xFF006B7A, cardW, cardH, this::openMoods), lp3);
        wrap.addView(row);
        return wrap;
    }

    private View exploreCard(String label, int icon, int color,
                             int w, int h, Runnable click) {
        Ui.P p = Ui.palette(host.dark());
        FrameLayout card = new FrameLayout(ctx);
        card.setBackground(Ui.rounded(p.surface, Ui.dp(ctx, 18)));
        card.setLayoutParams(new LinearLayout.LayoutParams(w, h));
        Ui.IconView iv = new Ui.IconView(ctx, icon);
        iv.setIconColor(color);
        iv.setStrokeUnits(2f);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                Ui.dp(ctx, 30), Ui.dp(ctx, 30));
        ilp.leftMargin = Ui.dp(ctx, 16);
        ilp.topMargin = Ui.dp(ctx, 16);
        card.addView(iv, ilp);
        TextView t = Ui.text(ctx, label, 19, true, p.text);
        t.setLineSpacing(0, 1.15f);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.BOTTOM | Gravity.START;
        tlp.leftMargin = Ui.dp(ctx, 16);
        tlp.bottomMargin = Ui.dp(ctx, 16);
        card.addView(t, tlp);
        Ui.a11y(card, label.replace("\n", " "), null);
        Ui.ripple(card, 18, host.dark());
        card.setOnClickListener(v -> click.run());
        return card;
    }

    // ---- Jenis musik & suasana -----------------------------------------

    public void openMoods() {
        if (AudioFx.isOfflineMode(ctx)) {
            host.toast("Mode offline aktif");
            return;
        }
        LinearLayout col = pushPage("Jenis\nmusik & suasana", "");
        LinearLayout body = bodyOf(col);
        loadMoods(body);
    }

    private void loadMoods(LinearLayout body) {
        final int g = nextLoadGen(body);
        body.removeAllViews();
        body.addView(Ui.loading(host, "Memuat…"));
        Ui.io(() -> {
            Api.MoodSectionsResult result = Api.moodSectionsResult();
            Ui.main(() -> {
                if (!currentLoad(body, g)) return;
                body.removeAllViews();
                List<Api.MoodSection> sections = result.sections;
                if (sections == null || sections.isEmpty()) {
                    body.addView(Ui.empty(host,
                            "Jenis musik & suasana tidak bisa dimuat.",
                            () -> {
                                Api.invalidatePageCache("moodSections");
                                loadMoods(body);
                            }));
                    return;
                }
                if (result.incomplete || result.failed) {
                    body.addView(loadFailure(
                            "Sebagian jenis musik belum bisa dimuat.",
                            () -> {
                                Api.invalidatePageCache("moodSections");
                                loadMoods(body);
                            }));
                }
                for (Api.MoodSection sec : sections) {
                    renderMoodSection(body, sec);
                }
            });
        });
    }

    private void renderMoodSection(LinearLayout body,
                                   Api.MoodSection sec) {
        if (sec == null || sec.buttons == null
                || sec.buttons.isEmpty()) return;
        Ui.P p = Ui.palette(host.dark());
        TextView title = Ui.text(ctx, sec.title, 22, true, p.text);
        title.setPadding(Ui.dp(ctx, 20), Ui.dp(ctx, 26),
                Ui.dp(ctx, 20), Ui.dp(ctx, 12));
        body.addView(title);
        int pad = Ui.dp(ctx, 20);
        int gap = Ui.dp(ctx, 12);
        int btnW = (screenW() - pad * 2 - gap) / 2;
        int btnH = Ui.dp(ctx, 52);
        for (int i = 0; i < sec.buttons.size(); i += 2) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(pad, 0, pad, 0);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, btnH);
            if (i > 0) rowLp.topMargin = Ui.dp(ctx, 10);
            row.setLayoutParams(rowLp);
            row.addView(moodButton(sec.buttons.get(i), btnW, btnH),
                    new LinearLayout.LayoutParams(btnW, btnH));
            if (i + 1 < sec.buttons.size()) {
                LinearLayout.LayoutParams lp2 =
                        new LinearLayout.LayoutParams(btnW, btnH);
                lp2.leftMargin = gap;
                row.addView(moodButton(sec.buttons.get(i + 1),
                        btnW, btnH), lp2);
            }
            body.addView(row);
        }
    }

    private View moodButton(Api.Mood mood, int w, int h) {
        Ui.P p = Ui.palette(host.dark());
        FrameLayout btn = new FrameLayout(ctx);
        btn.setBackground(Ui.rounded(p.surface, Ui.dp(ctx, 10)));
        // Garis warna di sisi kiri seperti YT Music.
        View stripe = new View(ctx);
        int color = mood.color != 0 ? (mood.color | 0xFF000000)
                : 0xFF8C8CA0;
        GradientDrawable sg = new GradientDrawable();
        sg.setColor(color);
        sg.setCornerRadii(new float[]{
                Ui.dp(ctx, 10), Ui.dp(ctx, 10), 0, 0,
                0, 0, Ui.dp(ctx, 10), Ui.dp(ctx, 10)});
        stripe.setBackground(sg);
        btn.addView(stripe, new FrameLayout.LayoutParams(
                Ui.dp(ctx, 6), ViewGroup.LayoutParams.MATCH_PARENT));
        TextView t = Ui.oneLine(Ui.text(ctx, mood.title, 15, true, p.text));
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.CENTER_VERTICAL;
        tlp.leftMargin = Ui.dp(ctx, 18);
        tlp.rightMargin = Ui.dp(ctx, 10);
        btn.addView(t, tlp);
        Ui.a11y(btn, nz(mood.title), null);
        Ui.ripple(btn, 10, host.dark());
        btn.setOnClickListener(v -> openCategory(mood));
        return btn;
    }

    /** Halaman tombol suasana/genre: section YT Music. */
    private void openCategory(Api.Mood mood) {
        if (AudioFx.isOfflineMode(ctx)) {
            host.toast("Mode offline aktif");
            return;
        }
        LinearLayout col = pushPage(nz(mood.title), "");
        LinearLayout body = bodyOf(col);
        openCategoryReload(mood, body);
    }

    private void openCategoryReload(Api.Mood mood,
                                    LinearLayout body) {
        final int g = nextLoadGen(body);
        body.removeAllViews();
        body.addView(Ui.loading(host, "Memuat…"));
        Ui.io(() -> {
            Api.SectionsResult result = Api.categoryShelvesResult(
                    mood.browseId, mood.params);
            Ui.main(() -> {
                if (!currentLoad(body, g)) return;
                body.removeAllViews();
                List<Api.Section> sections = result.sections;
                if (sections == null || sections.isEmpty()) {
                    body.addView(Ui.empty(host,
                            "Halaman ini tidak bisa dimuat. "
                                    + "Periksa koneksi lalu coba lagi.",
                            () -> {
                                Api.invalidatePageCache("category|" + nz(mood.browseId));
                                openCategoryReload(mood, body);
                            }));
                    return;
                }
                if (result.incomplete || result.failed
                        || result.droppedCount > 0) {
                    body.addView(loadFailure(
                            "Sebagian isi halaman ini belum bisa "
                                    + "dimuat.",
                            () -> {
                                Api.invalidatePageCache("category|" + nz(mood.browseId));
                                openCategoryReload(mood, body);
                            }));
                }
                for (Api.Section s : sections) {
                    // Section tanpa judul tetap isi sah:
                    // tampilkan kartunya, jangan buang utuh.
                    if (s == null || s.items == null
                            || s.items.isEmpty()) continue;
                    body.addView(sectionWithMore(s, false,
                            () -> {
                                Api.invalidatePageCache("category|" + nz(mood.browseId));
                                openCategoryReload(mood, body);
                            }));
                }
            });
        });
    }

    /** Section + Lihat Semua bila isinya lebih dari yang
     *  nyaman digeser / server punya halaman lanjutan /
     *  hasil ditandai belum lengkap. */
    private View sectionWithMore(Api.Section s, boolean cards) {
        return sectionWithMore(s, cards, null);
    }

    private View sectionWithMore(Api.Section s, boolean cards,
                                 Runnable reloadOwner) {
        // Lihat Semua hanya bila benar ada isi di luar
        // yang sudah tampil di rak / halaman lanjutan.
        boolean many = (s.items != null && s.items.size() > 20)
                || !nz(s.moreBrowseId).isEmpty();
        final Api.Section sec = s;
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        if (Ui.incompleteFlag(s) || s.droppedCount > 0) {
            // Coba lagi memuat ulang halaman pemiliknya,
            // bukan membuka Lihat Semua.
            wrap.addView(loadFailure(
                    s.droppedCount > 0
                            ? s.droppedCount + " isi belum bisa "
                                    + "ditampilkan."
                            : "Sebagian isi belum bisa dimuat.",
                    reloadOwner != null ? reloadOwner
                            : () -> openSectionAll(sec)));
        }
        if (nz(s.title).isEmpty()) {
            LinearLayout inner = new LinearLayout(ctx);
            inner.setOrientation(LinearLayout.VERTICAL);
            renderAllCards(inner, s.items, s.videoShelf);
            wrap.addView(inner);
            if (many) {
                TextView all = Ui.text(ctx, "Lihat Semua", 16,
                        true, Ui.ACCENT);
                all.setGravity(Gravity.CENTER);
                all.setMinHeight(Ui.dp(ctx, 48));
                all.setPadding(Ui.dp(ctx, 20), Ui.dp(ctx, 12),
                        Ui.dp(ctx, 20), Ui.dp(ctx, 12));
                Ui.a11y(all, "Lihat Semua", null);
                Ui.ripple(all, 999, host.dark());
                all.setOnClickListener(v -> openSectionAll(sec));
                wrap.addView(all);
            }
            return wrap;
        }
        wrap.addView(Ui.sectionView(host, s, cards,
                many ? () -> openSectionAll(sec) : null, 1));
        return wrap;
    }

    // ---- Tangga lagu -----------------------------------------------------

    public void openCharts() {
        if (AudioFx.isOfflineMode(ctx)) {
            host.toast("Mode offline aktif");
            return;
        }
        LinearLayout col = pushPage("Tangga lagu", "");
        Ui.P p = Ui.palette(host.dark());
        // Label wilayah mengikuti gl konten yang benar-benar
        // dipakai data; bukan pemilih palsu (tanpa ▾/aksi).
        String regionName = ContentLocale.countryName(ctx,
                ContentLocale.gl());
        TextView country = Ui.text(ctx, regionName, 15, true, p.text);
        country.setBackground(Ui.rounded(p.surface, Ui.dp(ctx, 999)));
        country.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 9),
                Ui.dp(ctx, 16), Ui.dp(ctx, 9));
        country.setContentDescription("Wilayah tangga lagu: " + regionName);
        country.setFocusable(false);
        LinearLayout countryRow = new LinearLayout(ctx);
        countryRow.setOrientation(LinearLayout.HORIZONTAL);
        countryRow.setPadding(Ui.dp(ctx, 20), Ui.dp(ctx, 10),
                Ui.dp(ctx, 20), 0);
        countryRow.addView(country);
        col.addView(countryRow);

        LinearLayout body = bodyOf(col);
        body.addView(Ui.loading(host, "Memuat…"));
        loadCharts(body);
    }

    private void loadCharts(LinearLayout body) {
        final int g = nextLoadGen(body);
        Ui.io(() -> {
            Api.SectionsResult result = Api.chartsSectionsResult();
            Ui.main(() -> {
                if (!currentLoad(body, g)) return;
                body.removeAllViews();
                List<Api.Section> sections = result.sections;
                if (sections == null || sections.isEmpty()) {
                    body.addView(Ui.empty(host,
                            "Tangga lagu tidak bisa dimuat. "
                                    + "Periksa koneksi lalu coba lagi.",
                            () -> {
                                Api.invalidatePageCache("charts");
                                body.removeAllViews();
                                body.addView(Ui.loading(host,
                                        "Memuat…"));
                                loadCharts(body);
                            }));
                    return;
                }
                if (result.incomplete || result.failed
                        || result.droppedCount > 0) {
                    body.addView(loadFailure(
                            "Sebagian tangga lagu belum bisa dimuat.",
                            () -> {
                                Api.invalidatePageCache("charts");
                                body.removeAllViews();
                                body.addView(Ui.loading(host,
                                        "Memuat…"));
                                loadCharts(body);
                            }));
                }
                for (Api.Section s : sections) {
                    if (s == null || s.items == null
                            || s.items.isEmpty()) continue;
                    // Tanpa tulisan Lihat semua / simbol ›
                    // (keputusan Denny untuk Tangga lagu).
                    if (isTopArtistsShelf(s)) {
                        body.addView(topArtistsSection(s));
                    } else if (nz(s.title).isEmpty()) {
                        LinearLayout inner = new LinearLayout(ctx);
                        inner.setOrientation(LinearLayout.VERTICAL);
                        renderAllCards(inner, s.items, s.videoShelf);
                        body.addView(inner);
                    } else {
                        body.addView(Ui.sectionView(host, s, true));
                    }
                }
            });
        });
    }

    /** Artis teratas: 4 baris, geser ke samping, peringkat+tren. */
    private View topArtistsSection(Api.Section section) {
        Ui.P p = Ui.palette(host.dark());
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wrapLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        wrapLp.topMargin = Ui.dp(ctx, 26);
        wrap.setLayoutParams(wrapLp);
        TextView title = Ui.text(ctx, section.title, 22, true, p.text);
        title.setPadding(Ui.dp(ctx, 20), 0, Ui.dp(ctx, 20), Ui.dp(ctx, 8));
        wrap.addView(title);

        List<Api.Item> items = section.items;
        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout pages = new LinearLayout(ctx);
        pages.setOrientation(LinearLayout.HORIZONTAL);
        pages.setPadding(0, 0, Ui.dp(ctx, 20), 0);
        int pageW = screenW() - Ui.dp(ctx, 46); // intipan kolom berikut
        int rowsPerPage = 4;
        int pageCount = (items.size() + rowsPerPage - 1) / rowsPerPage;
        for (int pg = 0; pg < pageCount; pg++) {
            LinearLayout page = new LinearLayout(ctx);
            page.setOrientation(LinearLayout.VERTICAL);
            for (int r = 0; r < rowsPerPage; r++) {
                int idx = pg * rowsPerPage + r;
                if (idx >= items.size()) break;
                page.addView(artistRankRow(items.get(idx), idx));
                if (r < rowsPerPage - 1 && idx + 1 < items.size()) {
                    View line = new View(ctx);
                    line.setBackgroundColor(p.line);
                    LinearLayout.LayoutParams llp =
                            new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, 1);
                    llp.leftMargin = Ui.dp(ctx, 118);
                    llp.rightMargin = Ui.dp(ctx, 20);
                    page.addView(line, llp);
                }
            }
            pages.addView(page, new LinearLayout.LayoutParams(pageW,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        hsv.addView(pages);
        wrap.addView(hsv);
        return wrap;
    }

    private View artistRankRow(Api.Item item, int idx) {
        Ui.P p = Ui.palette(host.dark());
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(ctx, 20), Ui.dp(ctx, 8),
                Ui.dp(ctx, 8), Ui.dp(ctx, 8));

        LinearLayout rankCol = new LinearLayout(ctx);
        rankCol.setOrientation(LinearLayout.VERTICAL);
        rankCol.setGravity(Gravity.CENTER_HORIZONTAL);
        String rank = nz(item.rank).isEmpty()
                ? String.valueOf(idx + 1) : item.rank;
        TextView rankTv = Ui.text(ctx, rank, 20, true, p.text);
        rankTv.setGravity(Gravity.CENTER);
        rankCol.addView(rankTv);
        String trend = nz(item.trend);
        boolean trendKnown = "naik".equals(trend)
                || "turun".equals(trend) || "tetap".equals(trend);
        // Tren tak dikenal tidak difabrikasi jadi "tetap";
        // warna digelapkan/diterangkan agar kontras cukup.
        TextView trendTv = Ui.text(ctx,
                "naik".equals(trend) ? "▲"
                        : "turun".equals(trend) ? "▼"
                        : trendKnown ? "●" : "",
                "tetap".equals(trend) ? 9 : 12,
                true,
                "naik".equals(trend)
                        ? (host.dark() ? 0xFF4ADE80 : 0xFF0B6E2F)
                        : "turun".equals(trend)
                        ? (host.dark() ? 0xFFFF8A8A : 0xFFB42318)
                        : p.muted);
        trendTv.setGravity(Gravity.CENTER);
        rankCol.addView(trendTv);
        row.addView(rankCol, new LinearLayout.LayoutParams(
                Ui.dp(ctx, 40), ViewGroup.LayoutParams.WRAP_CONTENT));

        Ui.RoundImage cover = new Ui.RoundImage(ctx, 999);
        cover.setBackgroundColor(p.surface2);
        Img.load(cover, item.thumbnail, 160);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                Ui.dp(ctx, 52), Ui.dp(ctx, 52));
        clp.leftMargin = Ui.dp(ctx, 6);
        row.addView(cover, clp);

        LinearLayout meta = new LinearLayout(ctx);
        meta.setOrientation(LinearLayout.VERTICAL);
        meta.addView(Ui.oneLine(Ui.text(ctx, item.title, 16, true,
                p.text)));
        if (!nz(item.subtitle).isEmpty()) {
            meta.addView(Ui.oneLine(Ui.text(ctx, item.subtitle, 13,
                    false, p.muted)));
        }
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mlp.leftMargin = Ui.dp(ctx, 12);
        row.addView(meta, mlp);

        // Artis bukan lagu: tidak ada titik tiga menu lagu.
        Ui.a11y(row, "Peringkat " + rank + ", " + nz(item.title)
                + (trendKnown ? ", tren " + trend : "")
                + (nz(item.subtitle).isEmpty()
                        ? "" : ", " + item.subtitle), null);
        Ui.ripple(row, 14, host.dark());
        row.setOnClickListener(v -> host.openItem(item));
        return row;
    }

    // ---- Rilis baru ------------------------------------------------------

    public void openNewReleases() {
        if (AudioFx.isOfflineMode(ctx)) {
            host.toast("Mode offline aktif");
            return;
        }
        LinearLayout col = pushPage("Rilis baru", "");
        LinearLayout body = bodyOf(col);
        body.addView(Ui.loading(host, "Memuat…"));
        loadNewReleases(body);
    }

    private void loadNewReleases(LinearLayout body) {
        final int g = nextLoadGen(body);
        Ui.io(() -> {
            Api.SectionsResult result =
                    Api.newReleasesSectionsResult();
            Ui.main(() -> {
                if (!currentLoad(body, g)) return;
                body.removeAllViews();
                List<Api.Section> sections = result.sections;
                if (sections == null || sections.isEmpty()) {
                    body.addView(Ui.empty(host,
                            "Rilis baru tidak bisa dimuat. "
                                    + "Periksa koneksi lalu coba lagi.",
                            () -> {
                                Api.invalidatePageCache("newReleases");
                                body.removeAllViews();
                                body.addView(Ui.loading(host,
                                        "Memuat…"));
                                loadNewReleases(body);
                            }));
                    return;
                }
                if (result.incomplete || result.failed
                        || result.droppedCount > 0) {
                    body.addView(loadFailure(
                            "Sebagian rilis baru belum bisa dimuat.",
                            () -> {
                                Api.invalidatePageCache("newReleases");
                                body.removeAllViews();
                                body.addView(Ui.loading(host,
                                        "Memuat…"));
                                loadNewReleases(body);
                            }));
                }
                for (Api.Section s : sections) {
                    if (s == null || s.items == null
                            || s.items.isEmpty()) continue;
                    // Lihat Semua hanya bila ada halaman
                    // lanjutan / isi di luar rak tampil.
                    boolean many = !nz(s.moreBrowseId).isEmpty()
                            || s.items.size() > 20;
                    final Api.Section sec = s;
                    if (nz(s.title).isEmpty()) {
                        // Hero RELEASED + Rilis Baru Mix di
                        // atas; item ke-3+ tidak dibuang.
                        body.addView(heroRow(s.items));
                        if (Ui.incompleteFlag(s)
                                || s.droppedCount > 0) {
                            body.addView(loadFailure(
                                    "Sebagian rilis unggulan belum "
                                            + "bisa dimuat.",
                                    () -> {
                                        Api.invalidatePageCache(
                                                "newReleases");
                                        body.removeAllViews();
                                        body.addView(Ui.loading(host,
                                                "Memuat…"));
                                        loadNewReleases(body);
                                    }));
                        }
                    } else if (isAlbumSingleShelf(s)) {
                        // 2 baris kartu geser.
                        body.addView(Ui.sectionView(host, s, true,
                                many ? () -> openMoreAll(sec) : null,
                                2));
                    } else {
                        body.addView(Ui.sectionView(host, s, true,
                                many ? () -> openMoreAll(sec) : null,
                                1));
                    }
                }
            });
        });
    }

    private View heroRow(List<Api.Item> items) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        if (items == null) return col;
        int gap = Ui.dp(ctx, 14);
        int cardW = (screenW() - Ui.dp(ctx, 40) - gap) / 2;
        int cardWDp = Math.round(cardW
                / ctx.getResources().getDisplayMetrics().density);
        // Semua item hero tampil (baris 2 kartu), bukan
        // hanya 2 pertama.
        for (int i = 0; i < items.size(); i += 2) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(Ui.dp(ctx, 20),
                    Ui.dp(ctx, i == 0 ? 18 : 14),
                    Ui.dp(ctx, 20), 0);
            for (int c = 0; c < 2 && i + c < items.size(); c++) {
                View card = Ui.itemCard(host, items.get(i + c),
                        false, cardWDp);
                LinearLayout.LayoutParams clp =
                        (LinearLayout.LayoutParams)
                                card.getLayoutParams();
                if (c > 0) clp.leftMargin = gap;
                row.addView(card);
            }
            col.addView(row);
        }
        return col;
    }
}
