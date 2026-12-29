package com.denny.music;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Perpustakaan + Lihat semua + Riwayat, and Cari (search), native
 * Java Views. Behaviour ported from index.html renderLibrary /
 * openLibrarySection / openHistory / renderSearch / addRecentSearch /
 * renderRecentSearches / doSearch. See NATIVE-SPEC-v1.0.9.md.
 *
 * Sub-pages (Lihat semua, Riwayat) are in-tab overlays over the tab
 * content, like the WebView #libpage / #detail overlays.
 */
public final class TabsLibrarySearch {

    private TabsLibrarySearch() {}

    public static Host.TabPage library(Host h) { return new LibraryPage(h); }

    public static Host.TabPage search(Host h) { return new SearchPage(h); }

    // ------------------------------------------------------------------
    // shared helpers
    // ------------------------------------------------------------------

    private static String nz(String s) { return s == null ? "" : s; }

    private static int dp(Host h, float v) { return Ui.dp(h.ctx(), v); }

    /** Bottom room for dock + mini player over edge-to-edge content. */
    private static int bottomPad(Host h) { return h.insetBottom() + dp(h, 120); }

    private static LinearLayout col(Context ctx) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private static LinearLayout row(Context ctx) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private static LinearLayout.LayoutParams weightLp() {
        return new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    /** Round account avatar; tap = account sheet (host.avatarClicked). */
    private static View avatarView(final Host host, int sizeDp) {
        Context ctx = host.ctx();
        Ui.P p = Ui.palette(host.dark());
        FrameLayout wrap = new FrameLayout(ctx);
        Ui.RoundImage img = new Ui.RoundImage(ctx, 999);
        img.setBackgroundColor(p.surface2);
        String photo = host.accountPhoto();
        boolean hasPhoto = photo != null && photo.startsWith("http");
        if (hasPhoto) Img.load(img, photo, 96);
        wrap.addView(img, new FrameLayout.LayoutParams(
                dp(host, sizeDp), dp(host, sizeDp)));
        if (!hasPhoto) {
            Ui.IconView icon = new Ui.IconView(ctx, Ui.IconView.PERSON);
            icon.setIconColor(p.muted);
            wrap.addView(icon, Ui.centered(dp(host, sizeDp * 0.58f),
                    dp(host, sizeDp * 0.58f)));
        }
        wrap.setLayoutParams(lp(dp(host, sizeDp), dp(host, sizeDp)));
        Ui.a11y(wrap, "Akun dan Pengaturan", null);
        Ui.expandTouch(wrap);
        wrap.setOnClickListener(v -> host.avatarClicked());
        return wrap;
    }

    /**
     * Sub-page header like JS libpageHeader: glass back chevron left,
     * optional glass sort + avatar right, big title below.
     */
    private static View subPageHeader(final Host host, String title,
                                      float titleSp,
                                      View.OnClickListener onBack,
                                      View.OnClickListener onSort) {
        return subPageHeader(host, title, titleSp, onBack, onSort, null);
    }

    private static View subPageHeader(final Host host, String title,
                                      float titleSp,
                                      View.OnClickListener onBack,
                                      View.OnClickListener onSort,
                                      View.OnClickListener onPlus) {
        Context ctx = host.ctx();
        Ui.P p = Ui.palette(host.dark());
        LinearLayout wrap = col(ctx);
        LinearLayout head = row(ctx);
        head.setPadding(dp(host, 20), host.insetTop() + dp(host, 10),
                dp(host, 20), dp(host, 6));
        // Denny: tombol atas kembali/sortir/+ header lebih
        // kecil (visual 44dp) dan kacanya lebih frosted
        // seperti foto referensi; acak/+ baris Putar tetap.
        View back = Ui.topGlassCircle(host,
                Ui.IconView.CHEVRON_LEFT, onBack);
        Ui.a11y(back, "Kembali", null);
        head.addView(back);
        head.addView(new View(ctx), weightLp());
        if (onPlus != null) {
            // Denny: Playlist baru bukan kartu lagi; tombol +
            // di kiri tombol urutkan kanan atas Lihat semua.
            View plus = Ui.topGlassCircle(host,
                    Ui.IconView.PLUS, onPlus);
            plus.setContentDescription("Playlist baru");
            head.addView(plus);
            // Pasangan +/sortir header lebih dekat seperti
            // mock revisi: spacer 5dp + inset visual
            // 1,5dp tiap tombol = celah visual ~8dp.
            View spacer = new View(ctx);
            head.addView(spacer, lp(dp(host, 5), 1));
        }
        if (onSort != null) {
            View sort = Ui.topGlassCircle(host,
                    Ui.IconView.SORT, onSort);
            Ui.a11y(sort, "Urutkan", null);
            head.addView(sort);
            View spacer = new View(ctx);
            head.addView(spacer, lp(dp(host, 10), 1));
        }
        head.addView(avatarView(host, 38));
        wrap.addView(head);
        TextView t = Ui.oneLine(Ui.text(ctx, title, titleSp, true, p.text));
        t.setPadding(dp(host, 20), dp(host, 4), dp(host, 20), dp(host, 14));
        wrap.addView(t);
        return wrap;
    }

    /** Login prompt card (JS .login-card); button opens the account sheet. */
    private static View loginCard(final Host host, String title, String sub) {
        Context ctx = host.ctx();
        Ui.P p = Ui.palette(host.dark());
        LinearLayout outer = col(ctx);
        outer.setPadding(dp(host, 20), dp(host, 8), dp(host, 20), dp(host, 4));
        LinearLayout card = col(ctx);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(Ui.rounded(p.surface, dp(host, 18)));
        card.setPadding(dp(host, 20), dp(host, 20), dp(host, 20), dp(host, 20));
        TextView lt = Ui.text(ctx, title, 18, true, p.text);
        lt.setGravity(Gravity.CENTER);
        card.addView(lt);
        TextView ls = Ui.text(ctx, sub, 14.5f, false, p.muted);
        ls.setGravity(Gravity.CENTER);
        ls.setLineSpacing(0, 1.35f);
        LinearLayout.LayoutParams lsLp = lp(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lsLp.topMargin = dp(host, 6);
        card.addView(ls, lsLp);
        TextView btn = Ui.text(ctx, "Masuk dengan Akun Google", 15.5f,
                true, Color.WHITE);
        btn.setBackground(Ui.rounded(Ui.ACCENT, dp(host, 999)));
        btn.setPadding(dp(host, 26), dp(host, 11), dp(host, 26), dp(host, 11));
        btn.setMinHeight(dp(host, 48));
        btn.setGravity(Gravity.CENTER);
        Ui.a11y(btn, "Masuk dengan Akun Google", null);
        btn.setOnClickListener(v -> host.avatarClicked());
        LinearLayout.LayoutParams btnLp = lp(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = dp(host, 14);
        card.addView(btn, btnLp);
        outer.addView(card);
        return outer;
    }

    /** Muted one-block text with page side padding (JS .sub). */
    private static View mutedBlock(Host host, String text) {
        Context ctx = host.ctx();
        Ui.P p = Ui.palette(host.dark());
        TextView t = Ui.text(ctx, text, 14, false, p.muted);
        t.setPadding(dp(host, 20), dp(host, 2), dp(host, 20), dp(host, 6));
        return t;
    }

    /** Section head: big title left, optional action ("Lihat Semua") right. */
    private static View sectionHead(final Host host, String title,
                                    String action,
                                    final View.OnClickListener onAction) {
        Context ctx = host.ctx();
        Ui.P p = Ui.palette(host.dark());
        LinearLayout head = row(ctx);
        head.setPadding(dp(host, 20), 0, dp(host, 20), dp(host, 12));
        TextView t = Ui.oneLine(Ui.text(ctx, title, 22, true, p.text));
        if (onAction != null) t.setOnClickListener(onAction);
        head.addView(t, weightLp());
        if (action != null && onAction != null) {
            TextView a = Ui.text(ctx, action, 16, false, p.text);
            a.setPadding(dp(host, 12), dp(host, 4), 0, dp(host, 4));
            a.setGravity(Gravity.CENTER_VERTICAL);
            Ui.a11y(a, action + " " + title, null);
            a.setOnClickListener(onAction);
            head.addView(a);
            Ui.expandTouch(a);
        }
        return head;
    }

    interface ItemTap { void tap(Api.Item item); }

    /**
     * Horizontal shelf of large cards (~158dp), title+caption 1 line
     * via Ui.itemCard. round=true only for Artis; Subscribe is square.
     * onTap overrides the card click (search records recent searches);
     * null keeps Ui.itemCard's default host.openItem.
     */
    private static View cardShelf(final Host host, List<Api.Item> items,
                                  boolean round, final ItemTap onTap,
                                  int limit) {
        Context ctx = host.ctx();
        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = row(ctx);
        row.setGravity(Gravity.TOP);
        row.setPadding(dp(host, 20), 0, dp(host, 20), dp(host, 2));
        int shown = 0;
        for (final Api.Item item : items) {
            if (shown >= limit) break;
            View card = Ui.itemCard(host, item, round, 158);
            if (onTap != null) {
                card.setOnClickListener(v -> onTap.tap(item));
            }
            LinearLayout.LayoutParams clp =
                    (LinearLayout.LayoutParams) card.getLayoutParams();
            if (shown > 0) clp.leftMargin = dp(host, 14);
            row.addView(card);
            shown++;
        }
        hsv.addView(row);
        return hsv;
    }

    /** Kartu aksi server "Playlist baru" (bukan playlist nyata). */
    private static boolean isNewPlaylistCard(Api.Item i) {
        if (i == null) return false;
        String t = nz(i.title).trim();
        return t.equalsIgnoreCase("Playlist baru")
                || t.equalsIgnoreCase("New playlist")
                || t.equalsIgnoreCase("Create playlist")
                || t.equalsIgnoreCase("Buat playlist");
    }

    /** Drop null/untitled items and the "Tambah podcast" card. */
    private static List<Api.Item> cleanItems(List<Api.Item> in) {
        List<Api.Item> out = new ArrayList<>();
        if (in == null) return out;
        for (Api.Item i : in) {
            if (i == null || nz(i.title).trim().isEmpty()) continue;
            String t = i.title.trim();
            if (t.equalsIgnoreCase("Tambah podcast")
                    || t.equalsIgnoreCase("Add podcast")) continue;
            out.add(i);
        }
        return out;
    }

    /** Parse a stored song array (history / favorites JSON). */
    private static List<InnerTube.Song> parseSongs(String json) {
        List<InnerTube.Song> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(nz(json).isEmpty() ? "[]" : json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                InnerTube.Song s = InnerTube.Song.fromJson(o);
                if (!nz(s.videoId).isEmpty() && !nz(s.title).isEmpty()) {
                    out.add(s);
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static List<Api.Item> songItems(List<InnerTube.Song> songs) {
        List<Api.Item> out = new ArrayList<>();
        for (InnerTube.Song s : songs) out.add(Api.Item.fromSong(s));
        return out;
    }

    /** In-tab overlay page container (Lihat semua / Riwayat). */
    private static class Overlay {
        final Host host;
        final FrameLayout root;
        boolean open = false;

        Overlay(Host host) {
            this.host = host;
            root = new FrameLayout(host.ctx());
            root.setBackgroundColor(Ui.palette(host.dark()).bg);
            root.setVisibility(View.GONE);
        }

        /** Show a fresh scroll page; returns its content column. */
        LinearLayout show() {
            Context ctx = host.ctx();
            root.removeAllViews();
            ScrollView scroll = new ScrollView(ctx);
            scroll.setVerticalScrollBarEnabled(false);
            LinearLayout content = col(ctx);
            content.setPadding(0, 0, 0, bottomPad(host));
            scroll.addView(content);
            root.addView(scroll, Ui.matchParent());
            host.registerScroll(scroll);
            root.setVisibility(View.VISIBLE);
            root.setAlpha(0f);
            root.setTranslationX(dp(host, 36));
            root.animate().alpha(1f).translationX(0f).setDuration(Ui.animMs(host.ctx(), 220)).start();
            open = true;
            return content;
        }

        void hide() {
            if (!open) return;
            open = false;
            root.animate().alpha(0f).translationX(dp(host, 36))
                    .setDuration(Ui.animMs(host.ctx(), 180))
                    .withEndAction(() -> {
                        root.setVisibility(View.GONE);
                        root.removeAllViews();
                    }).start();
        }
    }

    // ------------------------------------------------------------------
    // Perpustakaan
    // ------------------------------------------------------------------

    private static class LibSection {
        final String key, label, empty;
        final boolean round;

        LibSection(String key, String label, String empty, boolean round) {
            this.key = key;
            this.label = label;
            this.empty = empty;
            this.round = round;
        }
    }

    // JS LIB_SECTIONS (Api keys: playlist|album|artist|podcast|subscribe).
    private static final LibSection[] LIB_SECTIONS = {
            new LibSection("playlist", "Playlist",
                    "Belum ada playlist di akunmu.", false),
            new LibSection("album", "Album",
                    "Belum ada album yang disimpan di akunmu.", false),
            new LibSection("artist", "Artis",
                    "Belum ada artis di perpustakaanmu.", true),
            new LibSection("podcast", "Podcast",
                    "Belum ada podcast yang disimpan di akunmu.", false),
            new LibSection("subscribe", "Subscribe",
                    "Belum ada artis yang kamu subscribe.", false),
    };

    // ---- Statistik dengar --------------------------------------------------
    // Data: NativeData KEY_PLAY_STATS (event per lagu diputar,
    // playedSec = detik benar-benar didengar). Mock:
    // mock/wavebeat-statistik-dengar{,-kartu}.png -- ikuti aplikasi,
    // sederhana, ikon standar flat, logo WaveBeat garis-garis saja.

    private static class StatEvent {
        String videoId = "", title = "", artist = "", thumbnail = "";
        long ts = 0;
        double playedSec = 0;
    }

    private static List<StatEvent> statEvents(Host host) {
        List<StatEvent> out = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(
                    NativeData.playStatsJson(host.ctx()));
            JSONArray a = root.optJSONArray("events");
            if (a == null) return out;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                StatEvent e = new StatEvent();
                e.videoId = o.optString("videoId");
                e.title = o.optString("title");
                e.artist = o.optString("artist");
                e.thumbnail = o.optString("thumbnail");
                e.ts = o.optLong("ts");
                e.playedSec = o.optDouble("playedSec", 0);
                out.add(e);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /** period: 0 minggu ini (Senin-), 1 bulan ini, 2 semua.
     *  Event ts=0 (seed riwayat lama) hanya masuk "Semua". */
    private static List<StatEvent> statPeriod(List<StatEvent> all,
                                              int period) {
        if (period == 2) return all;
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (period == 1) {
            cal.set(Calendar.DAY_OF_MONTH, 1);
        } else {
            int dow = cal.get(Calendar.DAY_OF_WEEK); // Min=1..Sab=7
            cal.add(Calendar.DAY_OF_YEAR, -((dow + 5) % 7));
        }
        long from = cal.getTimeInMillis();
        List<StatEvent> out = new ArrayList<>();
        for (StatEvent e : all) if (e.ts >= from) out.add(e);
        return out;
    }

    private static double statTotalSec(List<StatEvent> events) {
        double s = 0;
        for (StatEvent e : events) s += Math.max(0, e.playedSec);
        return s;
    }

    /** 1228 -> "1.228" (pemisah ribuan Indonesia). */
    private static String fmtThousands(long n) {
        String s = String.valueOf(Math.abs(n));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && (s.length() - i) % 3 == 0) b.append('.');
            b.append(s.charAt(i));
        }
        return (n < 0 ? "-" : "") + b;
    }

    /** Detik -> "24 jam 36 mnt" / "36 mnt" / "0 mnt". */
    private static String fmtJamMnt(double sec) {
        long mnt = Math.round(sec / 60.0);
        if (mnt < 60) return mnt + " mnt";
        return (mnt / 60) + " jam " + (mnt % 60) + " mnt";
    }

    /** Detik -> "3,4 jam" (>= 1 jam) / "36 mnt". */
    private static String fmtJamDesimal(double sec) {
        if (sec < 3600) return Math.round(sec / 60.0) + " mnt";
        double jam = sec / 3600.0;
        String s = String.format(Locale.ROOT, "%.1f", jam)
                .replace('.', ',');
        if (s.endsWith(",0")) s = s.substring(0, s.length() - 2);
        return s + " jam";
    }

    private static GradientDrawable statGradient(float radiusPx) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF5B21B6, 0xFFA21CAF, 0xFFEC4899});
        g.setCornerRadius(radiusPx);
        return g;
    }

    /** Logo WaveBeat garis-garis saja: batang vertikal membulat
     *  tinggi bervariasi, tanpa ikon/not lain. */
    private static class BarsView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float[] heights;

        BarsView(Context ctx, int color, float[] heights) {
            super(ctx);
            this.heights = heights;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int n = heights.length;
            if (n == 0 || getWidth() <= 0 || getHeight() <= 0) return;
            float slot = getWidth() / (float) n;
            float w = slot * 0.52f;
            for (int i = 0; i < n; i++) {
                float h = Math.max(w, heights[i] * getHeight());
                float x = i * slot + (slot - w) / 2f;
                float y = (getHeight() - h) / 2f;
                canvas.drawRoundRect(new RectF(x, y, x + w, y + h),
                        w / 2f, w / 2f, paint);
            }
        }
    }

    private static BarsView waveBars(Host host, int color,
                                     int wDp, int hDp) {
        BarsView v = new BarsView(host.ctx(), color,
                new float[]{0.35f, 0.6f, 0.9f, 0.5f, 1f, 0.65f,
                        0.85f, 0.45f, 0.7f, 0.35f});
        v.setLayoutParams(lp(dp(host, wDp), dp(host, hDp)));
        return v;
    }

    private static class LibraryPage implements Host.TabPage {
        private final Host host;
        private final FrameLayout root;
        private final Map<String, List<Api.Item>> cache = new HashMap<>();
        private final Map<String, LinearLayout> bodies = new HashMap<>();
        private final Set<String> loading = new HashSet<>();
        // Section yang hasil terakhirnya belum lengkap
        // (halaman lanjutan gagal/batas tercapai): Lihat
        // Semua menampilkan keterangan + coba lagi, dan
        // hasil sebagian ini tidak dianggap final.
        private final Set<String> incompleteKeys = new HashSet<>();
        private final Map<String, List<Runnable>> waiters = new HashMap<>();
        private LinearLayout loginWrap;
        private LinearLayout statsWrap;
        private LinearLayout favoritesWrap;
        private Overlay overlay;
        private boolean built = false;
        private boolean builtDark;
        private String builtPhoto = "";
        private Boolean lastLoggedIn = null;
        private List<Api.Section> podcastShelves = null; // v1.8.2
        private boolean podcastLoading = false;
        private boolean podcastFailed = false;
        private final List<Runnable> podcastWaiters =
                new ArrayList<>();
        private String lastAccount = null;
        private Api.Item newPlaylistItem = null;
        private int generation = 0;

        LibraryPage(Host host) {
            this.host = host;
            root = new FrameLayout(host.ctx());
        }

        @Override public View view() {
            if (!built) build();
            return root;
        }

        private boolean loggedIn() {
            try {
                return Auth.isLoggedIn(host.ctx());
            } catch (Throwable t) {
                return false;
            }
        }

        private void build() {
            built = true;
            builtDark = host.dark();
            builtPhoto = nz(host.accountPhoto());
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            root.removeAllViews();
            root.setBackgroundColor(p.bg);
            bodies.clear();

            ScrollView scroll = new ScrollView(ctx);
            scroll.setVerticalScrollBarEnabled(false);
            LinearLayout content = col(ctx);
            content.setPadding(0, 0, 0, bottomPad(host));
            scroll.addView(content);
            root.addView(scroll, Ui.matchParent());

            // Tombol riwayat seperti mock disetujui Denny:
            // kaca frosted yang sama persis dengan tombol
            // kembali/berbagi/sortir (Ui.topGlassCircle,
            // visual 45dp, sentuh 48dp, ikon jam hitam),
            // sejajar tengah avatar. Margin kanan negatif
            // mengimbangi spacer header 12dp + tepi sentuh
            // 1,5dp sehingga celah visual ke avatar ~7,5dp
            // seperti mock (~17px pada screenshot 907px).
            View historyBtn = Ui.topGlassCircle(host,
                    Ui.IconView.CLOCK, v -> openHistory());
            LinearLayout.LayoutParams historyLp =
                    (LinearLayout.LayoutParams)
                            historyBtn.getLayoutParams();
            historyLp.rightMargin = -dp(host, 6);
            historyBtn.setLayoutParams(historyLp);
            content.addView(Ui.header(host, "Perpustakaan", historyBtn));

            loginWrap = col(ctx);
            content.addView(loginWrap);

            // Satu kartu Statistik dengar di atas Playlist.
            statsWrap = col(ctx);
            content.addView(statsWrap);

            for (final LibSection sec : LIB_SECTIONS) {
                LinearLayout wrap = col(ctx);
                LinearLayout.LayoutParams wlp = lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                wlp.topMargin = dp(host, 26);
                wrap.setLayoutParams(wlp);
                wrap.addView(sectionHead(host, sec.label, "Lihat Semua",
                        v -> openSection(sec)));
                LinearLayout body = col(ctx);
                bodies.put(sec.key, body);
                wrap.addView(body);
                content.addView(wrap);
            }

            favoritesWrap = col(ctx);
            content.addView(favoritesWrap);

            overlay = new Overlay(host);
            // Pull-to-refresh first so its indicator sits under overlay.
            Ui.pullRefresh(host, scroll, () -> refresh(true));
            root.addView(overlay.root, Ui.matchParent());
            host.registerScroll(scroll);

            renderAll();
            ensureLoad();
        }

        /** Login card + every section body + local favorites. */
        private void renderAll() {
            boolean in = loggedIn();
            lastLoggedIn = in;
            loginWrap.removeAllViews();
            if (!in) {
                loginWrap.addView(loginCard(host, "Masuk ke YouTube Music",
                        "Playlist, album, artis, podcast, dan Subscribe dari "
                                + "akunmu tampil di sini setelah masuk. Ketuk "
                                + "avatar di Beranda, atau tombol di bawah ini."));
            }
            renderStatsCard();
            for (LibSection sec : LIB_SECTIONS) renderSection(sec);
            renderFavorites();
        }

        private void renderSection(LibSection sec) {
            LinearLayout body = bodies.get(sec.key);
            if (body == null) return;
            body.removeAllViews();
            // v1.8.2 (Denny podcast kosong): discovery podcast
            // tampil walau belum login / belum ada tersimpan.
            if ("podcast".equals(sec.key)) {
                List<Api.Item> saved = loggedIn()
                        ? cache.get(sec.key) : null;
                if (saved != null && !saved.isEmpty()) {
                    body.addView(cardShelf(host, saved, false, null, 12));
                    return;
                }
                if (podcastShelves == null) {
                    if (podcastFailed
                            && !AudioFx.isOfflineMode(host.ctx())) {
                        body.addView(Ui.empty(host,
                                "Podcast belum bisa dimuat. "
                                        + "Periksa koneksi lalu coba lagi.",
                                () -> retryPodcast()));
                    } else {
                        body.addView(mutedBlock(host,
                                AudioFx.isOfflineMode(host.ctx())
                                        ? "Mode offline aktif."
                                        : "Memuat podcast…"));
                        fetchPodcast();
                    }
                } else if (podcastShelves.isEmpty()) {
                    body.addView(Ui.empty(host,
                            "Podcast belum bisa dimuat, atau "
                                    + sec.empty.toLowerCase(),
                            () -> retryPodcast()));
                } else {
                    int shown = 0;
                    for (Api.Section sh : podcastShelves) {
                        if (shown >= 3) break;
                        body.addView(sectionHead(host, sh.title,
                                null, null));
                        body.addView(cardShelf(host, sh.items,
                                false, null, 12));
                        shown++;
                    }
                }
                return;
            }
            if (!loggedIn()) {
                body.addView(mutedBlock(host,
                        "Masuk untuk melihat " + sec.label + " dari akunmu."));
                return;
            }
            List<Api.Item> items = cache.get(sec.key);
            if (items == null) {
                body.addView(mutedBlock(host,
                        AudioFx.isOfflineMode(host.ctx())
                                ? "Mode offline aktif. Lagu unduhan "
                                        + "ada di Pengaturan > "
                                        + "Unduhan offline."
                                : "Memuat…"));
            } else {
                List<Api.Item> visible = visibleItems(sec, items);
                if (visible.isEmpty()) {
                    body.addView(mutedBlock(host, sec.empty));
                } else {
                    body.addView(cardShelf(host, visible, sec.round,
                            null, 12));
                }
            }
        }

        /**
         * Playlist section tanpa kartu Playlist baru; item
         * aksinya disimpan untuk tombol + di Lihat semua,
         * jadi aksi lamanya tetap persis sama.
         */
        private List<Api.Item> visibleItems(LibSection sec,
                                            List<Api.Item> items) {
            if (!"playlist".equals(sec.key) || items == null)
                return items;
            List<Api.Item> visible = new ArrayList<>();
            for (Api.Item item : items) {
                if (isNewPlaylistCard(item)) {
                    newPlaylistItem = item;
                } else {
                    visible.add(item);
                }
            }
            return visible;
        }

        /** JS fallback: local favorites shelf at the bottom. */
        private void renderFavorites() {
            if (favoritesWrap == null) return;
            favoritesWrap.removeAllViews();
            List<InnerTube.Song> favs = parseSongs(
                    NativeData.favoritesJson(host.ctx()));
            if (favs.isEmpty()) return;
            LinearLayout wrap = col(host.ctx());
            LinearLayout.LayoutParams wlp = lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            wlp.topMargin = dp(host, 26);
            wrap.setLayoutParams(wlp);
            wrap.addView(sectionHead(host, "Favorit di HP Ini", null, null));
            wrap.addView(Ui.pagedSongs(host, songItems(favs)));
            favoritesWrap.addView(wrap);
        }

        private void retryPodcast() {
            podcastFailed = false;
            podcastShelves = null;
            Api.invalidatePageCache("podcast");
            for (LibSection sec : LIB_SECTIONS)
                if ("podcast".equals(sec.key)) renderSection(sec);
            fetchPodcast();
        }

        private void fetchPodcast() { fetchPodcast(null); }

        /** Penunggu Lihat Semua podcast dijalankan begitu
         *  hasil tiba (bukan cek sekali setelah 1200ms yang
         *  meninggalkan halaman loading selamanya). */
        private void fetchPodcast(Runnable done) {
            if (done != null) podcastWaiters.add(done);
            // Mode offline: jangan muat podcast jaringan.
            if (AudioFx.isOfflineMode(host.ctx())) {
                runPodcastWaiters();
                return;
            }
            if (podcastLoading) return;
            if (podcastShelves != null && !podcastShelves.isEmpty()) {
                runPodcastWaiters();
                return;
            }
            podcastLoading = true;
            podcastFailed = false;
            final int gen = generation;
            Ui.io(() -> {
                Api.SectionsResult got;
                try { got = Api.podcastSectionsResult(); }
                catch (Throwable t) {
                    got = new Api.SectionsResult();
                    got.failed = true;
                    got.incomplete = true;
                }
                final List<Api.Section> result = got.sections;
                final boolean failed = got.failed
                        || got.incomplete;
                Ui.main(() -> {
                    podcastLoading = false;
                    if (gen != generation) {
                        // Generasi lama: penunggu dibersihkan,
                        // bukan dibiarkan menggantung.
                        podcastWaiters.clear();
                        return;
                    }
                    podcastShelves = result;
                    podcastFailed = failed || result == null
                            || result.isEmpty();
                    for (LibSection sec : LIB_SECTIONS)
                        if ("podcast".equals(sec.key))
                            renderSection(sec);
                    runPodcastWaiters();
                });
            });
        }

        private void runPodcastWaiters() {
            List<Runnable> list = new ArrayList<>(podcastWaiters);
            podcastWaiters.clear();
            for (Runnable r : list) {
                try { r.run(); } catch (Throwable ignored) {}
            }
        }

        private void ensureLoad() {
            // Mode offline: Perpus lokal saja (statistik,
            // favorit, riwayat); rak akun tidak dimuat.
            // Mematikan mode lalu buka Perpus lagi memuatnya.
            if (AudioFx.isOfflineMode(host.ctx())) return;
            if (!loggedIn()) return;
            for (LibSection sec : LIB_SECTIONS) {
                if (!cache.containsKey(sec.key)) fetch(sec, null);
            }
        }

        private void fetch(final LibSection sec, Runnable done) {
            if (done != null) {
                List<Runnable> list = waiters.get(sec.key);
                if (list == null) {
                    list = new ArrayList<>();
                    waiters.put(sec.key, list);
                }
                list.add(done);
            }
            if (!loading.add(sec.key)) return;
            final int gen = generation;
            Ui.io(() -> {
                Api.GridResult result;
                try {
                    result = Api.libraryResult(sec.key, first -> {
                        // Halaman pertama tiba: rak depan tampil
                        // sekarang, halaman berikut dilengkapi di
                        // belakang. Penunggu Lihat Semua belum
                        // dijalankan sampai hasil akhir tiba.
                        List<Api.Item> firstItems =
                                cleanItems(first);
                        Ui.main(() -> {
                            if (gen != generation) return;
                            if (!cache.containsKey(sec.key)
                                    || incompleteKeys
                                            .contains(sec.key)) {
                                cache.put(sec.key, firstItems);
                                renderSection(sec);
                            }
                        });
                    });
                } catch (Throwable t) {
                    result = new Api.GridResult(
                            new ArrayList<>(), true);
                }
                final Api.GridResult finalResult = result;
                final List<Api.Item> items =
                        cleanItems(result.items);
                Ui.main(() -> {
                    loading.remove(sec.key);
                    if (gen != generation) {
                        // Hasil generasi lama dibuang DAN
                        // penunggunya dibersihkan, supaya tidak
                        // dijalankan oleh muatan berikutnya
                        // dengan halaman basi.
                        waiters.remove(sec.key);
                        return;
                    }
                    cache.put(sec.key, items);
                    if (finalResult.incomplete) {
                        incompleteKeys.add(sec.key);
                    } else {
                        incompleteKeys.remove(sec.key);
                    }
                    renderSection(sec);
                    List<Runnable> list = waiters.remove(sec.key);
                    if (list != null) {
                        for (Runnable r : list) {
                            try { r.run(); } catch (Throwable ignored) {}
                        }
                    }
                });
            });
        }

        @Override public void refresh(boolean force) {
            if (!built) { build(); return; }
            if (force) {
                generation++;
                loading.clear();
                waiters.clear();
                podcastWaiters.clear();
                cache.clear();
                incompleteKeys.clear();
                Api.invalidatePageCache("library|");
                Api.invalidatePageCache("podcast");
                podcastShelves = null; // v1.8.2
                podcastLoading = false;
                podcastFailed = false;
                renderAll();
                ensureLoad();
            } else {
                renderAll();
                ensureLoad();
            }
        }

        @Override public void onShow() {
            if (!built) { build(); return; }
            if (builtDark != host.dark()
                    || !builtPhoto.equals(nz(host.accountPhoto()))) {
                build(); // theme/account changed: rebuild, cache kept
                return;
            }
            String acc = nz(host.accountKey());
            boolean accountChanged = lastAccount != null
                    && !acc.equals(lastAccount);
            lastAccount = acc;
            if (lastLoggedIn == null || lastLoggedIn != loggedIn()
                    || accountChanged) {
                // Keluar/ganti akun (termasuk akun lain yang
                // sama-sama masuk): cache akun lama dibuang.
                generation++;
                loading.clear();
                waiters.clear();
                podcastWaiters.clear();
                cache.clear();
                incompleteKeys.clear();
                podcastShelves = null;
                podcastFailed = false;
                renderAll();
                ensureLoad();
            } else {
                renderStatsCard();
                renderFavorites();
                ensureLoad();
            }
        }

        // ---- Lihat semua ------------------------------------------------

        private void openSection(final LibSection sec) {
            LinearLayout content = overlay.show();
            final boolean[] sorted = {false};
            final LinearLayout body = col(host.ctx());
            final Runnable render = () -> renderGrid(sec, body, sorted[0]);
            content.addView(subPageHeader(host, sec.label, 28,
                    v -> overlay.hide(),
                    v -> {
                        sorted[0] = !sorted[0];
                        render.run();
                        host.toast(sorted[0]
                                ? "Diurutkan A–Z" : "Urutan semula");
                    },
                    "playlist".equals(sec.key)
                            ? v -> showCreatePlaylist(sec, body, sorted)
                            : null));
            content.addView(body);

            // v1.8.2 halaman Podcast penuh: semua rak discovery.
            if ("podcast".equals(sec.key)) {
                List<Api.Item> saved = loggedIn()
                        ? cache.get(sec.key) : null;
                if ((saved == null || saved.isEmpty())
                        && !incompleteKeys.contains(sec.key)
                        && !loading.contains(sec.key)) {
                    renderPodcastAll(sec, body);
                    return;
                }
            }
            if (!loggedIn()) {
                body.addView(loginCard(host,
                        "Masuk untuk melihat " + sec.label + " kamu",
                        sec.label + " dari akun YouTube Music kamu tampil di "
                                + "halaman ini setelah masuk."));
                return;
            }
            if (loading.contains(sec.key)) {
                // Bergabung ke muatan yang sedang berjalan:
                // halaman ini menunggu hasil lengkapnya, bukan
                // menampilkan halaman pertama seolah semuanya.
                body.addView(Ui.loading(host, "Memuat " + sec.label + "…"));
                fetch(sec, render);
            } else if (cache.containsKey(sec.key)) {
                render.run();
            } else {
                body.addView(Ui.loading(host, "Memuat " + sec.label + "…"));
                fetch(sec, render);
            }
        }


        /** Lihat Semua Podcast: semua rak discovery, semua
         *  item tiap rak (grid, bukan rak terpotong 24),
         *  menunggu hasil lewat waiter, gagal = coba lagi. */
        private void renderPodcastAll(final LibSection sec,
                                      final LinearLayout body) {
            body.removeAllViews();
            if (AudioFx.isOfflineMode(host.ctx())) {
                body.addView(Ui.empty(host,
                        "Mode offline aktif. Podcast butuh internet.",
                        null));
                return;
            }
            if (podcastShelves == null
                    || podcastShelves.isEmpty()) {
                if (podcastFailed && !podcastLoading) {
                    body.addView(Ui.empty(host,
                            "Podcast belum bisa dimuat. "
                                    + "Periksa koneksi lalu coba lagi.",
                            () -> {
                                podcastFailed = false;
                                podcastShelves = null;
                                Api.invalidatePageCache("podcast");
                                renderPodcastAll(sec, body);
                            }));
                    return;
                }
                body.addView(Ui.loading(host, "Memuat Podcast…"));
                fetchPodcast(() -> {
                    if (overlay.open) renderPodcastAll(sec, body);
                });
                return;
            }
            for (Api.Section sh : podcastShelves) {
                body.addView(sectionHead(host, sh.title, null, null));
                if (Ui.incompleteFlag(sh)) {
                    body.addView(Ui.empty(host,
                            "Sebagian podcast belum bisa dimuat.",
                            () -> {
                                podcastShelves = null;
                                podcastFailed = false;
                                Api.invalidatePageCache("podcast");
                                renderPodcastAll(sec, body);
                            }));
                }
                body.addView(podcastGrid(sh.items));
            }
        }

        private View podcastGrid(List<Api.Item> items) {
            LinearLayout grid = col(host.ctx());
            grid.setPadding(dp(host, 20), dp(host, 4), dp(host, 20), 0);
            int screenDp = Math.round(host.ctx().getResources()
                    .getDisplayMetrics().widthPixels
                    / host.ctx().getResources()
                            .getDisplayMetrics().density);
            int cellDp = Math.max(80, (screenDp - 40 - 16) / 2);
            List<Api.Item> list = cleanItems(items);
            for (int i = 0; i < list.size(); i += 2) {
                LinearLayout gridRow = row(host.ctx());
                gridRow.setGravity(Gravity.TOP);
                LinearLayout.LayoutParams rlp = lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = dp(host, 20);
                gridRow.setLayoutParams(rlp);
                gridRow.addView(gridCell(list.get(i), false, cellDp));
                if (i + 1 < list.size()) {
                    View cell = gridCell(list.get(i + 1), false, cellDp);
                    LinearLayout.LayoutParams clp =
                            (LinearLayout.LayoutParams)
                                    cell.getLayoutParams();
                    clp.leftMargin = dp(host, 16);
                    gridRow.addView(cell);
                }
                grid.addView(gridRow);
            }
            return grid;
        }

        /** Tombol +: dialog buat playlist, bukan halaman baru. */
        private void showCreatePlaylist(final LibSection sec,
                                        final LinearLayout body,
                                        final boolean[] sorted) {
            if (!loggedIn()) {
                host.toast("Masuk dulu untuk membuat playlist");
                return;
            }
            Context ctx = host.ctx();
            Ui.P pal = Ui.palette(host.dark());
            LinearLayout panel = SongMenu.newPanel(ctx, pal);
            TextView head = Ui.text(ctx, "Playlist baru", 19, true, pal.text);
            head.setGravity(Gravity.CENTER);
            head.setPadding(dp(host, 16), dp(host, 14), dp(host, 16), dp(host, 4));
            panel.addView(head);
            final EditText input = new EditText(ctx);
            input.setHint("Nama playlist");
            input.setSingleLine(true);
            input.setTextColor(pal.text);
            input.setHintTextColor(pal.muted);
            input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            input.setPadding(dp(host, 16), dp(host, 12), dp(host, 16), dp(host, 12));
            input.setBackground(Ui.rounded(pal.surface2, dp(host, 14)));
            LinearLayout.LayoutParams ilp = lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.setMargins(dp(host, 16), dp(host, 8), dp(host, 16), dp(host, 8));
            panel.addView(input, ilp);
            LinearLayout btns = row(ctx);
            btns.setGravity(Gravity.CENTER);
            btns.setPadding(dp(host, 16), dp(host, 4), dp(host, 16), dp(host, 14));
            final android.app.Dialog[] dlg = new android.app.Dialog[1];
            TextView cancel = Ui.text(ctx, "Batal", 15.5f, true, pal.muted);
            cancel.setGravity(Gravity.CENTER);
            cancel.setMinHeight(dp(host, 48));
            Ui.a11y(cancel, "Batal", null);
            cancel.setPadding(dp(host, 22), dp(host, 11), dp(host, 22), dp(host, 11));
            cancel.setOnClickListener(v -> { if (dlg[0] != null) dlg[0].dismiss(); });
            TextView create = Ui.text(ctx, "Buat", 15.5f, true, Color.WHITE);
            create.setGravity(Gravity.CENTER);
            create.setBackground(Ui.rounded(Ui.ACCENT, dp(host, 999)));
            create.setMinHeight(dp(host, 48));
            Ui.a11y(create, "Buat playlist", null);
            create.setPadding(dp(host, 26), dp(host, 11), dp(host, 26), dp(host, 11));
            LinearLayout.LayoutParams clp = lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = dp(host, 12);
            btns.addView(cancel);
            btns.addView(create, clp);
            panel.addView(btns);
            create.setOnClickListener(v -> {
                String title = input.getText().toString().trim();
                if (title.isEmpty()) {
                    host.toast("Isi nama playlist dulu");
                    return;
                }
                create.setEnabled(false);
                cancel.setEnabled(false);
                create.setText("Membuat…");
                Ui.io(() -> {
                    Api.MutationResult mut;
                    try { mut = Api.createPlaylistResult(title); }
                    catch (Throwable t) {
                        mut = new Api.MutationResult();
                    }
                    final boolean done = mut.ok;
                    final boolean authExpired = mut.authExpired;
                    Ui.main(() -> {
                        if (!done) {
                            // Gagal: dialog TETAP terbuka dan
                            // judul yang diketik tidak hilang,
                            // bisa langsung coba lagi.
                            create.setEnabled(true);
                            cancel.setEnabled(true);
                            create.setText("Buat");
                            host.toast(authExpired
                                    ? "Sesi berakhir. Masuk lagi, "
                                            + "judulmu tetap di sini"
                                    : "Gagal membuat playlist. "
                                            + "Judulmu tetap di sini, "
                                            + "coba lagi ya");
                            return;
                        }
                        if (dlg[0] != null) dlg[0].dismiss();
                        cache.remove(sec.key);
                        incompleteKeys.remove(sec.key);
                        Api.invalidatePageCache("library|");
                        fetch(sec, () -> {
                            renderSection(sec);
                            renderGrid(sec, body, sorted[0]);
                            // Sukses hanya diklaim bila playlist
                            // benar-benar muncul di akun.
                            boolean appears = false;
                            List<Api.Item> items = cache.get(sec.key);
                            if (items != null) {
                                for (Api.Item i : items) {
                                    if (title.equalsIgnoreCase(
                                            nz(i.title).trim())) {
                                        appears = true;
                                        break;
                                    }
                                }
                            }
                            host.toast(appears
                                    ? "Playlist \u201c" + title
                                            + "\u201d dibuat"
                                    : "Playlist belum muncul di "
                                            + "akunmu. Muat ulang "
                                            + "Perpus untuk memeriksa");
                        });
                    });
                });
            });
            dlg[0] = SongMenu.showSheet(host, panel, true);
            input.requestFocus();
            input.postDelayed(() -> {
                try {
                    InputMethodManager imm = (InputMethodManager)
                            ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(input,
                            InputMethodManager.SHOW_IMPLICIT);
                } catch (Throwable ignored) {}
            }, 250);
        }

        /** Keterangan hasil belum lengkap + ketuk coba lagi. */
        private View libraryFailure(final LibSection sec,
                                    final LinearLayout body,
                                    final boolean sorted) {
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            LinearLayout col = col(ctx);
            col.setGravity(Gravity.CENTER);
            col.setPadding(dp(host, 24), dp(host, 20),
                    dp(host, 24), dp(host, 4));
            TextView t = Ui.text(ctx,
                    "Sebagian " + sec.label
                            + " belum bisa dimuat. Yang tampil "
                            + "di bawah ini belum tentu semuanya.",
                    15, false, p.muted);
            t.setGravity(Gravity.CENTER);
            col.addView(t);
            TextView btn = Ui.text(ctx, "Coba lagi", 15, true,
                    Ui.ACCENT);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(dp(host, 18), dp(host, 12),
                    dp(host, 18), dp(host, 12));
            btn.setMinHeight(dp(host, 48));
            btn.setGravity(Gravity.CENTER);
            Ui.a11y(btn, "Coba lagi", null);
            btn.setOnClickListener(v -> {
                body.removeAllViews();
                body.addView(Ui.loading(host,
                        "Memuat " + sec.label + "…"));
                fetch(sec, () -> renderGrid(sec, body, sorted));
            });
            LinearLayout.LayoutParams lp = lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(host, 6);
            col.addView(btn, lp);
            return col;
        }

        private void renderGrid(LibSection sec, LinearLayout body,
                                boolean sorted) {
            body.removeAllViews();
            List<Api.Item> items = cache.get(sec.key);
            if (items == null) {
                body.addView(Ui.loading(host, "Memuat " + sec.label + "…"));
                return;
            }
            if (items.isEmpty()) {
                boolean incomplete =
                        incompleteKeys.contains(sec.key);
                body.addView(Ui.empty(host,
                        incomplete
                                ? sec.label
                                        + " belum bisa dimuat. "
                                        + "Periksa koneksi lalu "
                                        + "coba lagi."
                                : sec.empty,
                        () -> {
                            body.removeAllViews();
                            body.addView(Ui.loading(host,
                                    "Memuat " + sec.label + "…"));
                            fetch(sec, () -> renderGrid(
                                    sec, body, sorted));
                        }));
                return;
            }
            List<Api.Item> list = new ArrayList<>(
                    visibleItems(sec, items));
            if (list.isEmpty()) {
                body.addView(Ui.empty(host, sec.empty, null));
                return;
            }
            if (incompleteKeys.contains(sec.key)) {
                body.addView(libraryFailure(sec, body, sorted));
            }
            if (sorted) {
                final Collator collator =
                        Collator.getInstance(new Locale("id"));
                Collections.sort(list, (a, b) -> collator.compare(
                        nz(a.title), nz(b.title)));
            }
            // 2-column grid: 20dp side padding, 16dp column gap.
            int screenDp = Math.round(host.ctx().getResources()
                    .getDisplayMetrics().widthPixels
                    / host.ctx().getResources().getDisplayMetrics().density);
            int cellDp = Math.max(80, (screenDp - 40 - 16) / 2);
            LinearLayout grid = col(host.ctx());
            grid.setPadding(dp(host, 20), dp(host, 8), dp(host, 20), 0);
            for (int i = 0; i < list.size(); i += 2) {
                LinearLayout gridRow = row(host.ctx());
                gridRow.setGravity(Gravity.TOP);
                LinearLayout.LayoutParams rlp = lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = dp(host, 20);
                gridRow.setLayoutParams(rlp);
                gridRow.addView(gridCell(list.get(i), sec.round, cellDp));
                if (i + 1 < list.size()) {
                    View cell = gridCell(list.get(i + 1), sec.round, cellDp);
                    LinearLayout.LayoutParams clp =
                            (LinearLayout.LayoutParams) cell.getLayoutParams();
                    clp.leftMargin = dp(host, 16);
                    gridRow.addView(cell);
                }
                grid.addView(gridRow);
            }
            body.addView(grid);
        }

        /** Grid cell: square cover (round for Artis), name+caption 1 line. */
        private View gridCell(final Api.Item item, boolean round, int cellDp) {
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            LinearLayout cell = col(ctx);
            int w = dp(host, cellDp);
            FrameLayout coverWrap = new FrameLayout(ctx);
            Ui.RoundImage cover = new Ui.RoundImage(ctx, round ? 999 : 14);
            cover.setBackgroundColor(p.surface2);
            boolean hasThumb = !nz(item.thumbnail).isEmpty();
            if (hasThumb) Img.load(cover, item.thumbnail, cellDp * 2);
            coverWrap.addView(cover, new FrameLayout.LayoutParams(w, w));
            if (!hasThumb) {
                Ui.IconView ph = new Ui.IconView(ctx, Ui.IconView.PERSON);
                ph.setIconColor(p.muted);
                coverWrap.addView(ph, Ui.centered(dp(host, 56), dp(host, 56)));
            }
            cell.addView(coverWrap, lp(w, w));
            TextView title = Ui.oneLine(Ui.text(ctx, item.title, 15, false,
                    p.text));
            title.setTypeface(Ui.font(ctx, 700));
            if (round) title.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tlp = lp(w,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(host, 8);
            cell.addView(title, tlp);
            TextView cap = Ui.oneLine(Ui.text(ctx, Ui.captionOf(item), 13,
                    false, p.muted));
            if (round) cap.setGravity(Gravity.CENTER);
            cell.addView(cap, lp(w, ViewGroup.LayoutParams.WRAP_CONTENT));
            cell.setLayoutParams(lp(w, ViewGroup.LayoutParams.WRAP_CONTENT));
            cell.setOnClickListener(v -> host.openItem(item));
            Ui.a11y(cell, nz(item.title) + ", "
                    + Ui.captionOf(item), null);
            // Long-press menu lagu hanya untuk lagu sungguhan;
            // album/artis/playlist/podcast membuka halamannya
            // dengan ketuk biasa, bukan menu rusak.
            if (Ui.isSongItem(item)) {
                cell.setOnLongClickListener(v -> {
                    host.songMenuLong(item.toSong());
                    return true;
                });
            }
            return cell;
        }

        // ---- Statistik dengar -------------------------------------------

        private String statsAccountName() {
            String name = nz(host.accountName()).trim();
            // Nama akun lama tidak boleh tampil setelah
            // keluar/ganti akun.
            return name.isEmpty() ? "Pengguna WaveBeat" : name;
        }

        /** Satu kartu gradasi di atas Playlist (mock kartu). */
        private void renderStatsCard() {
            if (statsWrap == null) return;
            statsWrap.removeAllViews();
            Context ctx = host.ctx();
            List<StatEvent> all = statEvents(host);
            long menit = Math.round(statTotalSec(all) / 60.0);

            LinearLayout card = col(ctx);
            card.setBackground(statGradient(dp(host, 24)));
            card.setPadding(dp(host, 20), dp(host, 18),
                    dp(host, 20), dp(host, 18));
            LinearLayout.LayoutParams cardLp = lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cardLp.leftMargin = dp(host, 20);
            cardLp.rightMargin = dp(host, 20);
            cardLp.topMargin = dp(host, 18);
            card.setLayoutParams(cardLp);

            LinearLayout top = row(ctx);
            TextView label = Ui.text(ctx, "STATISTIK DENGAR", 13,
                    true, Color.WHITE);
            label.setLetterSpacing(0.12f);
            top.addView(label, weightLp());
            top.addView(waveBars(host, Color.WHITE, 54, 22));
            card.addView(top);

            TextView big = Ui.text(ctx, fmtThousands(menit), 44,
                    true, Color.WHITE);
            big.setTypeface(Ui.font(ctx, 800));
            LinearLayout.LayoutParams bigLp = lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            bigLp.topMargin = dp(host, 10);
            card.addView(big, bigLp);

            TextView unit = Ui.text(ctx, "MENIT DIDENGARKAN", 13,
                    true, 0xE6FFFFFF);
            unit.setLetterSpacing(0.12f);
            card.addView(unit);

            LinearLayout bottom = row(ctx);
            bottom.setGravity(Gravity.BOTTOM);
            LinearLayout meta = col(ctx);
            TextView name = Ui.oneLine(Ui.text(ctx,
                    statsAccountName(), 16, true, Color.WHITE));
            meta.addView(name);
            TextView sub = Ui.oneLine(Ui.text(ctx,
                    fmtThousands(all.size())
                            + " lagu diputar \u00b7 Semua waktu",
                    14, false, 0xE6FFFFFF));
            meta.addView(sub);
            bottom.addView(meta, weightLp());
            TextView detail = Ui.text(ctx, "Lihat detail \u203a", 15,
                    true, Color.WHITE);
            bottom.addView(detail);
            LinearLayout.LayoutParams bottomLp = lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            bottomLp.topMargin = dp(host, 16);
            card.addView(bottom, bottomLp);

            Ui.a11y(card, "Statistik dengar, "
                    + fmtThousands(menit) + " menit didengarkan",
                    null);
            card.setOnClickListener(v -> openStats());
            statsWrap.addView(card);
        }

        /** Halaman Statistik dengar (mock halaman). */
        private void openStats() {
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            LinearLayout content = overlay.show();
            LinearLayout head = row(ctx);
            head.setPadding(dp(host, 20), host.insetTop() + dp(host, 10),
                    dp(host, 20), dp(host, 10));
            View statsBack = Ui.topGlassCircle(host,
                    Ui.IconView.CHEVRON_LEFT, v -> overlay.hide());
            Ui.a11y(statsBack, "Kembali", null);
            head.addView(statsBack);
            TextView title = Ui.text(ctx, "Statistik dengar", 26,
                    true, p.text);
            LinearLayout.LayoutParams titleLp = lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            titleLp.leftMargin = dp(host, 14);
            head.addView(title, titleLp);
            content.addView(head);
            LinearLayout body = col(ctx);
            content.addView(body);
            renderStatsBody(body, 0);
        }

        private void renderStatsBody(LinearLayout body, int period) {
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            body.removeAllViews();
            List<StatEvent> events = statPeriod(statEvents(host), period);
            double totalSec = statTotalSec(events);

            // Chip periode.
            LinearLayout chips = row(ctx);
            chips.setPadding(dp(host, 20), dp(host, 4),
                    dp(host, 20), dp(host, 16));
            String[] labels = {"Minggu ini", "Bulan ini", "Semua"};
            for (int i = 0; i < labels.length; i++) {
                final int per = i;
                TextView chip = Ui.text(ctx, labels[i], 15, true,
                        per == period ? Color.WHITE : p.muted);
                chip.setGravity(Gravity.CENTER);
                chip.setPadding(dp(host, 18), dp(host, 9),
                        dp(host, 18), dp(host, 9));
                chip.setBackground(per == period
                        ? statGradient(dp(host, 999))
                        : Ui.rounded(p.surface, dp(host, 999)));
                chip.setMinHeight(dp(host, 48));
                Ui.a11y(chip, labels[i],
                        per == period ? Boolean.TRUE : Boolean.FALSE);
                chip.setOnClickListener(v -> renderStatsBody(body, per));
                LinearLayout.LayoutParams chipLp = lp(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) chipLp.leftMargin = dp(host, 10);
                chips.addView(chip, chipLp);
            }
            body.addView(chips);

            // Kartu total.
            LinearLayout hero = col(ctx);
            hero.setBackground(statGradient(dp(host, 24)));
            hero.setPadding(dp(host, 20), dp(host, 18),
                    dp(host, 20), dp(host, 18));
            LinearLayout.LayoutParams heroLp = lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            heroLp.leftMargin = dp(host, 20);
            heroLp.rightMargin = dp(host, 20);
            hero.setLayoutParams(heroLp);
            LinearLayout heroTop = row(ctx);
            Ui.IconView clock = new Ui.IconView(ctx, Ui.IconView.CLOCK);
            clock.setIconColor(Color.WHITE);
            clock.setStrokeUnits(1.9f);
            heroTop.addView(clock, lp(dp(host, 24), dp(host, 24)));
            TextView heroLabel = Ui.text(ctx, "Total waktu dengar",
                    16, true, 0xE6FFFFFF);
            LinearLayout.LayoutParams hlLp = lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            hlLp.leftMargin = dp(host, 10);
            heroTop.addView(heroLabel, hlLp);
            hero.addView(heroTop);
            TextView heroBig = Ui.text(ctx, fmtJamMnt(totalSec), 38,
                    true, Color.WHITE);
            heroBig.setTypeface(Ui.font(ctx, 800));
            LinearLayout.LayoutParams hbLp = lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            hbLp.topMargin = dp(host, 8);
            hero.addView(heroBig, hbLp);
            LinearLayout heroBottom = row(ctx);
            heroBottom.setGravity(Gravity.BOTTOM);
            String periodWord = period == 0 ? "minggu ini"
                    : period == 1 ? "bulan ini" : "semua waktu";
            heroBottom.addView(Ui.oneLine(Ui.text(ctx,
                    fmtThousands(events.size()) + " lagu diputar "
                            + periodWord, 15, false, 0xE6FFFFFF)),
                    weightLp());
            heroBottom.addView(waveBars(host, Color.WHITE, 72, 30));
            hero.addView(heroBottom);
            body.addView(hero);

            if (events.isEmpty()) {
                body.addView(mutedBlock(host,
                        "Belum ada lagu diputar pada periode ini."));
                return;
            }

            boolean dated = false;
            for (StatEvent e : events) if (e.ts > 0) dated = true;
            if (dated) body.addView(statsPerHari(events));
            body.addView(statsTopSongs(events));
            body.addView(statsTopArtists(events));
        }

        /** Kartu Per hari: total per hari Sen-Min pada periode. */
        private View statsPerHari(List<StatEvent> events) {
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            double[] perDay = new double[7]; // 0=Sen .. 6=Min
            Calendar cal = Calendar.getInstance();
            for (StatEvent e : events) {
                if (e.ts <= 0) continue;
                cal.setTimeInMillis(e.ts);
                int idx = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7;
                perDay[idx] += Math.max(0, e.playedSec);
            }
            double max = 0;
            int maxIdx = -1;
            for (int i = 0; i < 7; i++) {
                if (perDay[i] > max) { max = perDay[i]; maxIdx = i; }
            }
            LinearLayout card = col(ctx);
            card.setBackground(Ui.rounded(p.surface, dp(host, 20)));
            card.setPadding(dp(host, 18), dp(host, 16),
                    dp(host, 18), dp(host, 14));
            LinearLayout.LayoutParams cardLp = lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cardLp.leftMargin = dp(host, 20);
            cardLp.rightMargin = dp(host, 20);
            cardLp.topMargin = dp(host, 16);
            card.setLayoutParams(cardLp);
            LinearLayout head = row(ctx);
            head.addView(waveBars(host, 0xFF7C3AED, 26, 18));
            TextView t = Ui.text(ctx, "Per hari", 18, true, p.text);
            LinearLayout.LayoutParams tLp = lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tLp.leftMargin = dp(host, 10);
            head.addView(t, tLp);
            card.addView(head);

            LinearLayout bars = row(ctx);
            bars.setGravity(Gravity.BOTTOM);
            LinearLayout.LayoutParams barsLp = lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            barsLp.topMargin = dp(host, 12);
            String[] days = {"Sen", "Sel", "Rab", "Kam", "Jum",
                    "Sab", "Min"};
            for (int i = 0; i < 7; i++) {
                LinearLayout colDay = col(ctx);
                colDay.setGravity(Gravity.CENTER_HORIZONTAL);
                TextView val = Ui.text(ctx,
                        i == maxIdx && max > 0
                                ? fmtJamDesimal(max) : "",
                        13, true, 0xFFDB2777);
                val.setGravity(Gravity.CENTER);
                colDay.addView(val);
                int hDp = max > 0
                        ? Math.max(14, (int) Math.round(
                                14 + 62 * perDay[i] / max))
                        : 14;
                View bar = new View(ctx);
                bar.setBackground(i == maxIdx && max > 0
                        ? statGradient(dp(host, 10))
                        : Ui.rounded(p.dark ? 0xFF3B3554 : 0xFFDDD6FE,
                                dp(host, 10)));
                LinearLayout.LayoutParams barLp = lp(dp(host, 34),
                        dp(host, hDp));
                barLp.topMargin = dp(host, 6);
                colDay.addView(bar, barLp);
                TextView day = Ui.text(ctx, days[i], 13, false,
                        p.muted);
                day.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams dayLp = lp(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                dayLp.topMargin = dp(host, 8);
                colDay.addView(day, dayLp);
                bars.addView(colDay, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
            card.addView(bars, barsLp);
            return card;
        }

        private View statsSectionTitle(int iconType, int iconColor,
                                       String title) {
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            LinearLayout head = row(ctx);
            head.setPadding(dp(host, 20), dp(host, 24),
                    dp(host, 20), dp(host, 10));
            Ui.IconView icon = new Ui.IconView(ctx, iconType);
            icon.setIconColor(iconColor);
            icon.setStrokeUnits(1.9f);
            head.addView(icon, lp(dp(host, 26), dp(host, 26)));
            TextView t = Ui.text(ctx, title, 21, true, p.text);
            LinearLayout.LayoutParams tLp = lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tLp.leftMargin = dp(host, 10);
            head.addView(t, tLp);
            return head;
        }

        /** Lagu paling sering: 3 teratas menurut jumlah putar. */
        private View statsTopSongs(List<StatEvent> events) {
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            Map<String, StatEvent> byId = new HashMap<>();
            Map<String, int[]> counts = new HashMap<>();
            Map<String, Double> secs = new HashMap<>();
            for (StatEvent e : events) {
                String key = e.videoId.isEmpty()
                        ? e.title + "|" + e.artist : e.videoId;
                byId.put(key, e);
                int[] c = counts.get(key);
                if (c == null) { c = new int[1]; counts.put(key, c); }
                c[0]++;
                Double s = secs.get(key);
                secs.put(key, (s == null ? 0 : s)
                        + Math.max(0, e.playedSec));
            }
            List<String> keys = new ArrayList<>(counts.keySet());
            Collections.sort(keys, (a, b) -> {
                int c = Integer.compare(counts.get(b)[0],
                        counts.get(a)[0]);
                return c != 0 ? c : Double.compare(secs.get(b),
                        secs.get(a));
            });
            LinearLayout wrap = col(ctx);
            wrap.addView(statsSectionTitle(Ui.IconView.WAVE, 0xFFDB2777, "Lagu paling sering"));
            int rank = 0;
            for (String key : keys) {
                if (rank++ >= 3) break;
                StatEvent e = byId.get(key);
                LinearLayout r = row(ctx);
                r.setPadding(dp(host, 20), dp(host, 7),
                        dp(host, 20), dp(host, 7));
                TextView num = Ui.text(ctx, String.valueOf(rank), 18,
                        true, rank == 1 ? 0xFFDB2777 : p.muted);
                num.setGravity(Gravity.CENTER);
                r.addView(num, lp(dp(host, 28),
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                FrameLayout coverWrap = new FrameLayout(ctx);
                Ui.RoundImage cover = new Ui.RoundImage(ctx, 12);
                cover.setBackground(statGradient(dp(host, 12)));
                coverWrap.addView(cover, new FrameLayout.LayoutParams(
                        dp(host, 52), dp(host, 52)));
                if (!nz(e.thumbnail).isEmpty()) {
                    Img.load(cover, e.thumbnail, 160);
                } else {
                    Ui.IconView wave = new Ui.IconView(ctx,
                            Ui.IconView.WAVE);
                    wave.setIconColor(Color.WHITE);
                    coverWrap.addView(wave, Ui.centered(dp(host, 26),
                            dp(host, 26)));
                }
                LinearLayout.LayoutParams coverLp = lp(dp(host, 52),
                        dp(host, 52));
                coverLp.leftMargin = dp(host, 8);
                r.addView(coverWrap, coverLp);
                LinearLayout meta = col(ctx);
                meta.addView(Ui.oneLine(Ui.text(ctx, e.title, 17,
                        true, p.text)));
                meta.addView(Ui.oneLine(Ui.text(ctx, e.artist, 14,
                        false, p.muted)));
                LinearLayout.LayoutParams metaLp = weightLp();
                metaLp.leftMargin = dp(host, 14);
                r.addView(meta, metaLp);
                TextView pill = Ui.text(ctx, counts.get(key)[0] + "\u00d7",
                        15, true, 0xFFDB2777);
                pill.setBackground(Ui.rounded(
                        p.dark ? 0xFF3A2432 : 0xFFFCE7F3, dp(host, 999)));
                pill.setPadding(dp(host, 12), dp(host, 5),
                        dp(host, 12), dp(host, 5));
                r.addView(pill);
                wrap.addView(r);
            }
            return wrap;
        }

        /** Artis paling sering: 3 teratas menurut waktu dengar. */
        private View statsTopArtists(List<StatEvent> events) {
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            Map<String, Double> secs = new HashMap<>();
            Map<String, Integer> counts = new HashMap<>();
            // Cover artis (Denny 2026-12-28): statistik tidak
            // menyimpan foto artis, jadi lingkaran artis diisi
            // cover lagu artis itu yang paling lama didengar
            // (thumbnail sudah tersimpan di event, tampil juga
            // untuk riwayat lama tanpa jaringan tambahan).
            Map<String, Double> songSecs = new HashMap<>();
            Map<String, String> coverByArtist = new HashMap<>();
            Map<String, Double> coverSecs = new HashMap<>();
            for (StatEvent e : events) {
                String artist = nz(e.artist).trim();
                if (artist.isEmpty()) continue;
                Double s = secs.get(artist);
                secs.put(artist, (s == null ? 0 : s)
                        + Math.max(0, e.playedSec));
                Integer c = counts.get(artist);
                counts.put(artist, (c == null ? 0 : c) + 1);
                if (!nz(e.thumbnail).isEmpty()) {
                    String songKey = artist + "|"
                            + (e.videoId.isEmpty()
                                    ? e.title : e.videoId);
                    Double ss = songSecs.get(songKey);
                    double total = (ss == null ? 0 : ss)
                            + Math.max(0, e.playedSec);
                    songSecs.put(songKey, total);
                    Double best = coverSecs.get(artist);
                    if (best == null || total > best) {
                        coverSecs.put(artist, total);
                        coverByArtist.put(artist, e.thumbnail);
                    }
                }
            }
            List<String> artists = new ArrayList<>(secs.keySet());
            Collections.sort(artists, (a, b) -> {
                int c = Double.compare(secs.get(b), secs.get(a));
                return c != 0 ? c : Integer.compare(counts.get(b),
                        counts.get(a));
            });
            LinearLayout wrap = col(ctx);
            wrap.addView(statsSectionTitle(Ui.IconView.PERSON, 0xFF7C3AED, "Artis paling sering"));
            int rank = 0;
            for (String artist : artists) {
                if (rank++ >= 3) break;
                LinearLayout r = row(ctx);
                r.setPadding(dp(host, 20), dp(host, 7),
                        dp(host, 20), dp(host, 7));
                TextView num = Ui.text(ctx, String.valueOf(rank), 18,
                        true, rank == 1 ? 0xFFDB2777 : p.muted);
                num.setGravity(Gravity.CENTER);
                r.addView(num, lp(dp(host, 28),
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                // Cover membulat (lingkaran) di atas huruf
                // awal: cover tampil bila ada, huruf awal
                // tetap jadi cadangan bila thumbnail kosong
                // atau gagal dimuat.
                FrameLayout coverWrap = new FrameLayout(ctx);
                TextView initial = Ui.text(ctx,
                        artist.substring(0, 1).toUpperCase(Locale.ROOT),
                        20, true, Color.WHITE);
                initial.setGravity(Gravity.CENTER);
                initial.setBackground(statGradient(dp(host, 999)));
                coverWrap.addView(initial, new FrameLayout.LayoutParams(
                        dp(host, 52), dp(host, 52)));
                String thumb = coverByArtist.get(artist);
                if (thumb != null && !thumb.isEmpty()) {
                    Ui.RoundImage cover = new Ui.RoundImage(ctx, 999);
                    coverWrap.addView(cover,
                            new FrameLayout.LayoutParams(
                                    dp(host, 52), dp(host, 52)));
                    Img.load(cover, thumb, 160);
                }
                LinearLayout.LayoutParams coverLp = lp(dp(host, 52),
                        dp(host, 52));
                coverLp.leftMargin = dp(host, 8);
                r.addView(coverWrap, coverLp);
                TextView name = Ui.oneLine(Ui.text(ctx, artist, 17,
                        true, p.text));
                LinearLayout.LayoutParams nameLp = weightLp();
                nameLp.leftMargin = dp(host, 14);
                r.addView(name, nameLp);
                r.addView(Ui.text(ctx,
                        fmtJamDesimal(secs.get(artist)), 16, false,
                        p.muted));
                wrap.addView(r);
            }
            return wrap;
        }

        // ---- Riwayat ----------------------------------------------------

        private void openHistory() {
            LinearLayout content = overlay.show();
            content.addView(subPageHeader(host, "Riwayat", 32,
                    v -> overlay.hide(), null));
            final List<InnerTube.Song> songs = parseSongs(
                    NativeData.historyJson(host.ctx()));
            if (songs.isEmpty()) {
                content.addView(Ui.empty(host,
                        "Belum ada lagu yang diputar.", null));
                return;
            }
            List<Api.Item> items = songItems(songs);
            for (int i = 0; i < items.size(); i++) {
                final int index = i;
                View rowView = Ui.songRow(host, items.get(i), items, true);
                // Tap plays with the whole history as the queue.
                rowView.setOnClickListener(
                        v -> host.playSongs(songs, index));
                content.addView(rowView);
            }
        }
    }

    // ------------------------------------------------------------------
    // Cari
    // ------------------------------------------------------------------

    private static class RecentEntry {
        Api.Item item;
        boolean query; // legacy plain-string entry
    }

    private static List<RecentEntry> parseRecents(Context ctx) {
        List<RecentEntry> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(NativeData.recentSearchesJson(ctx));
            for (int i = 0; i < a.length(); i++) {
                Object o = a.opt(i);
                RecentEntry e = new RecentEntry();
                Api.Item item = new Api.Item();
                if (o instanceof String) {
                    e.query = true;
                    item.kind = "query";
                    item.title = (String) o;
                    item.subtitle = "Pencarian";
                } else if (o instanceof JSONObject) {
                    JSONObject j = (JSONObject) o;
                    item.kind = j.optString("kind", "song");
                    item.title = j.optString("title");
                    item.subtitle = j.optString("subtitle");
                    item.artist = j.optString("artist");
                    item.artistId = j.optString("artistId");
                    item.album = j.optString("album");
                    item.albumId = j.optString("albumId");
                    item.thumbnail = j.optString("thumbnail");
                    item.browseId = j.optString("browseId");
                    item.videoId = j.optString("videoId");
                    item.durationSec = j.optInt("durationSec", 0);
                } else {
                    continue;
                }
                if (nz(item.title).isEmpty()) continue;
                e.item = item;
                out.add(e);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static String recentKey(String videoId, String browseId,
                                    String title) {
        if (!nz(videoId).isEmpty()) return videoId;
        if (!nz(browseId).isEmpty()) return browseId;
        return nz(title);
    }

    /** JS addRecentSearch: same JSON shape, dedup, newest first, max 20. */
    private static void addRecentSearch(Context ctx, Api.Item item) {
        if (ctx == null || item == null || nz(item.title).isEmpty()) return;
        try {
            JSONObject entry = new JSONObject();
            entry.put("kind", nz(item.kind).isEmpty() ? "song" : item.kind);
            entry.put("title", item.title);
            entry.put("subtitle", !nz(item.subtitle).isEmpty()
                    ? item.subtitle : nz(item.artist));
            entry.put("artist", nz(item.artist));
            entry.put("thumbnail", nz(item.thumbnail));
            entry.put("browseId", nz(item.browseId));
            entry.put("videoId", nz(item.videoId));
            entry.put("artistId", nz(item.artistId));
            entry.put("album", nz(item.album));
            entry.put("albumId", nz(item.albumId));
            entry.put("durationSec", item.durationSec);
            String key = recentKey(item.videoId, item.browseId, item.title);

            JSONArray cur;
            try {
                cur = new JSONArray(NativeData.recentSearchesJson(ctx));
            } catch (Throwable t) {
                cur = new JSONArray();
            }
            JSONArray out = new JSONArray();
            out.put(entry);
            for (int i = 0; i < cur.length() && out.length() < 20; i++) {
                Object o = cur.opt(i);
                String k;
                if (o instanceof String) {
                    k = (String) o;
                } else if (o instanceof JSONObject) {
                    JSONObject j = (JSONObject) o;
                    k = recentKey(j.optString("videoId"),
                            j.optString("browseId"), j.optString("title"));
                } else {
                    continue;
                }
                if (k.equals(key)) continue;
                out.put(o);
            }
            NativeData.setRaw(ctx, NativeData.KEY_RECENT_SEARCHES,
                    out.toString());
        } catch (Throwable ignored) {}
    }

    private static class SearchPage implements Host.TabPage {
        private final Host host;
        private final FrameLayout root;
        private EditText input;
        private View clearBtn;
        private LinearLayout results;
        private String query = "";
        private List<Api.Section> lastSections = null;
        private String lastQuery = "";
        private boolean showingResults = false;
        private boolean suppressWatcher = false;
        private boolean built = false;
        private boolean builtDark;
        private String builtPhoto = "";
        private String lastAccount = null;
        private boolean searchIncomplete = false;
        private int seq = 0;
        private int allSeq = 0;
        private Runnable pendingSearch = null;

        SearchPage(Host host) {
            this.host = host;
            root = new FrameLayout(host.ctx());
        }

        @Override public View view() {
            if (!built) build();
            return root;
        }

        private void build() {
            built = true;
            builtDark = host.dark();
            builtPhoto = nz(host.accountPhoto());
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            root.removeAllViews();
            root.setBackgroundColor(p.bg);

            ScrollView scroll = new ScrollView(ctx);
            scroll.setVerticalScrollBarEnabled(false);
            LinearLayout content = col(ctx);
            content.setPadding(0, 0, 0, bottomPad(host));
            scroll.addView(content);
            root.addView(scroll, Ui.matchParent());

            // Search pill + avatar (JS .search-top / .search-box).
            LinearLayout top = row(ctx);
            top.setPadding(dp(host, 20), host.insetTop() + dp(host, 12),
                    dp(host, 20), dp(host, 8));
            LinearLayout pill = row(ctx);
            pill.setBackground(Ui.rounded(
                    p.dark ? 0x1AFFFFFF : 0x0F000000, dp(host, 999)));
            pill.setPadding(dp(host, 18), dp(host, 6), dp(host, 12), dp(host, 6));
            Ui.IconView searchIcon = new Ui.IconView(ctx, Ui.IconView.SEARCH);
            searchIcon.setIconColor(p.muted);
            pill.addView(searchIcon, lp(dp(host, 20), dp(host, 20)));

            input = new EditText(ctx);
            input.setHint("Artis, Lagu, Lirik, dan Lainnya");
            input.setHintTextColor(p.muted);
            input.setTextColor(p.text);
            input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
            input.setTypeface(Ui.font(ctx, 400));
            input.setSingleLine(true);
            input.setBackground(null);
            input.setPadding(dp(host, 9), dp(host, 8), dp(host, 4), dp(host, 8));
            input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
            input.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
            LinearLayout.LayoutParams inputLp = weightLp();
            pill.addView(input, inputLp);

            FrameLayout clear = new FrameLayout(ctx);
            Ui.IconView x = new Ui.IconView(ctx, Ui.IconView.X);
            x.setIconColor(p.muted);
            clear.addView(x, Ui.centered(dp(host, 16), dp(host, 16)));
            clear.setVisibility(View.GONE);
            Ui.a11y(clear, "Hapus pencarian", null);
            Ui.expandTouch(clear);
            clear.setOnClickListener(v -> {
                suppressWatcher = true;
                input.setText("");
                suppressWatcher = false;
                query = "";
                clearBtn.setVisibility(View.GONE);
                seq++; // cancel any in-flight render
                renderRecent();
            });
            clearBtn = clear;
            pill.addView(clear, lp(dp(host, 32), dp(host, 36)));

            top.addView(pill, weightLp());
            View spacer = new View(ctx);
            top.addView(spacer, lp(dp(host, 12), 1));
            top.addView(avatarView(host, 40));
            content.addView(top);

            results = col(ctx);
            content.addView(results);

            input.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s,
                        int a, int b, int c) {}
                @Override public void onTextChanged(CharSequence s,
                        int a, int b, int c) {}
                @Override public void afterTextChanged(Editable s) {
                    if (suppressWatcher) return;
                    query = s == null ? "" : s.toString();
                    clearBtn.setVisibility(query.isEmpty()
                            ? View.GONE : View.VISIBLE);
                    if (pendingSearch != null) {
                        input.removeCallbacks(pendingSearch);
                        pendingSearch = null;
                    }
                    final String q = query.trim();
                    if (q.length() < 2) {
                        seq++;
                        renderRecent();
                        return;
                    }
                    pendingSearch = () -> {
                        if (q.equals(query.trim())) doSearch(q);
                    };
                    input.postDelayed(pendingSearch, 300);
                }
            });
            input.setOnEditorActionListener((v, actionId, event) -> {
                String q = query.trim();
                hideKeyboard();
                if (q.length() >= 2) doSearch(q);
                else renderRecent();
                return true;
            });

            Ui.pullRefresh(host, scroll, () -> refresh(true));
            host.registerScroll(scroll);

            // Restore state after a theme/account rebuild.
            if (!query.isEmpty()) {
                suppressWatcher = true;
                input.setText(query);
                input.setSelection(query.length());
                suppressWatcher = false;
                clearBtn.setVisibility(View.VISIBLE);
            }
            if (showingResults && lastSections != null
                    && query.trim().length() >= 2) {
                renderSections(lastSections, lastQuery);
            } else {
                renderRecent();
            }
        }

        private void hideKeyboard() {
            try {
                InputMethodManager imm = (InputMethodManager) host.ctx()
                        .getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null && input != null) {
                    imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
                }
            } catch (Throwable ignored) {}
        }

        @Override public void refresh(boolean force) {
            if (!built) { build(); return; }
            // Refresh initial content / current results; never clear
            // the typed text or the recent-search history.
            String q = query.trim();
            if (q.length() >= 2) {
                if (force) Api.invalidatePageCache("search|");
                doSearch(q);
            } else renderRecent();
        }

        @Override public void onShow() {
            if (!built) { build(); return; }
            String acc = nz(host.accountKey());
            boolean accountChanged = lastAccount != null
                    && !acc.equals(lastAccount);
            lastAccount = acc;
            if (accountChanged) {
                // Hasil akun lama tidak dipertahankan.
                lastSections = null;
                showingResults = false;
                searchIncomplete = false;
                seq++;
                allSeq++;
                Api.invalidatePageCache("search|");
            }
            if (builtDark != host.dark()
                    || !builtPhoto.equals(nz(host.accountPhoto()))) {
                build(); // preserves query + results
                return;
            }
            if (!showingResults) renderRecent();
        }

        // ---- recent searches -------------------------------------------

        private void renderRecent() {
            showingResults = false;
            if (results == null) return;
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            results.removeAllViews();
            final List<RecentEntry> entries = parseRecents(ctx);
            if (entries.isEmpty()) {
                TextView empty = Ui.text(ctx,
                        "Cari artis, lagu, atau lirik favoritmu.",
                        15, false, p.muted);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(host, 24), dp(host, 48),
                        dp(host, 24), dp(host, 48));
                results.addView(empty);
                return;
            }
            LinearLayout head = row(ctx);
            head.setPadding(dp(host, 20), dp(host, 20), dp(host, 20), dp(host, 6));
            head.addView(Ui.oneLine(Ui.text(ctx, "Pencarian terbaru",
                    24, true, p.text)), weightLp());
            TextView clearAll = Ui.text(ctx, "Hapus", 16, false, p.text);
            clearAll.setPadding(dp(host, 12), dp(host, 4), 0, dp(host, 4));
            clearAll.setGravity(Gravity.CENTER_VERTICAL);
            Ui.a11y(clearAll, "Hapus pencarian terbaru", null);
            Ui.expandTouch(clearAll);
            clearAll.setOnClickListener(v -> {
                NativeData.setRaw(ctx, NativeData.KEY_RECENT_SEARCHES, "[]");
                renderRecent();
            });
            head.addView(clearAll);
            results.addView(head);

            for (int i = 0; i < entries.size(); i++) {
                results.addView(recentRow(entries.get(i), i,
                        i == entries.size() - 1));
            }
        }

        private View recentRow(final RecentEntry entry, final int index,
                               boolean last) {
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            final Api.Item item = entry.item;
            LinearLayout wrap = col(ctx);
            LinearLayout rowView = row(ctx);
            rowView.setPadding(dp(host, 20), dp(host, 7),
                    dp(host, 12), dp(host, 7));

            FrameLayout coverWrap = new FrameLayout(ctx);
            Ui.RoundImage cover = new Ui.RoundImage(ctx, 8);
            cover.setBackgroundColor(p.surface2);
            boolean hasThumb = !nz(item.thumbnail).isEmpty();
            if (hasThumb) Img.load(cover, item.thumbnail, 120);
            coverWrap.addView(cover, new FrameLayout.LayoutParams(
                    dp(host, 52), dp(host, 52)));
            if (!hasThumb) {
                Ui.IconView ph = new Ui.IconView(ctx, Ui.IconView.PERSON);
                ph.setIconColor(p.muted);
                coverWrap.addView(ph, Ui.centered(dp(host, 26), dp(host, 26)));
            }
            rowView.addView(coverWrap, lp(dp(host, 52), dp(host, 52)));

            LinearLayout meta = col(ctx);
            meta.addView(Ui.oneLine(Ui.text(ctx, item.title, 16, false,
                    p.text)));
            String sub = !nz(item.subtitle).isEmpty()
                    ? item.subtitle : nz(item.artist);
            meta.addView(Ui.oneLine(Ui.text(ctx, sub, 14, false, p.muted)));
            LinearLayout.LayoutParams metaLp = weightLp();
            metaLp.leftMargin = dp(host, 12);
            rowView.addView(meta, metaLp);

            FrameLayout xBtn = new FrameLayout(ctx);
            Ui.IconView x = new Ui.IconView(ctx, Ui.IconView.X);
            x.setIconColor(p.muted);
            xBtn.addView(x, Ui.centered(dp(host, 17), dp(host, 17)));
            Ui.a11y(xBtn, "Hapus " + nz(item.title)
                    + " dari pencarian terbaru", null);
            Ui.expandTouch(xBtn);
            xBtn.setOnClickListener(v -> {
                removeRecentAt(index);
                renderRecent();
            });
            rowView.addView(xBtn, lp(dp(host, 36), dp(host, 44)));

            Ui.a11y(rowView, nz(item.title) + ", " + sub, null);
            rowView.setOnClickListener(v -> openRecent(entry));
            wrap.addView(rowView);
            if (!last) {
                View divider = new View(ctx);
                divider.setBackgroundColor(p.line);
                LinearLayout.LayoutParams dlp = lp(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1,
                                dp(host, 1) / 2));
                dlp.leftMargin = dp(host, 84);
                dlp.rightMargin = dp(host, 20);
                wrap.addView(divider, dlp);
            }
            return wrap;
        }

        private void removeRecentAt(int index) {
            Context ctx = host.ctx();
            try {
                JSONArray cur = new JSONArray(
                        NativeData.recentSearchesJson(ctx));
                JSONArray out = new JSONArray();
                for (int i = 0; i < cur.length(); i++) {
                    if (i != index) out.put(cur.opt(i));
                }
                NativeData.setRaw(ctx, NativeData.KEY_RECENT_SEARCHES,
                        out.toString());
            } catch (Throwable ignored) {}
        }

        private void openRecent(RecentEntry entry) {
            Api.Item item = entry.item;
            if (entry.query || "query".equals(item.kind)) {
                query = item.title;
                suppressWatcher = true;
                input.setText(item.title);
                input.setSelection(item.title.length());
                suppressWatcher = false;
                clearBtn.setVisibility(View.VISIBLE);
                doSearch(item.title.trim());
                return;
            }
            addRecentSearch(host.ctx(), item);
            renderRecent(); // newest-first order, still behind playback
            if ("song".equals(item.kind) && !nz(item.videoId).isEmpty()) {
                List<Api.Item> context = new ArrayList<>();
                context.add(item);
                host.playItem(item, context);
            } else {
                host.openItem(item);
            }
        }

        // ---- search results --------------------------------------------

        private void doSearch(final String q) {
            if (q == null || q.trim().length() < 2) {
                renderRecent();
                return;
            }
            showingResults = true;
            searchIncomplete = false;
            final int mySeq = ++seq;
            results.removeAllViews();
            results.addView(Ui.loading(host, "Mencari…"));
            // Progresif: grup yang tiba duluan langsung tampil,
            // tidak menunggu enam grup selesai semua.
            Ui.io(() -> Api.searchProgressiveResult(q,
                    (result, done) -> Ui.main(() -> {
                        List<Api.Section> sections = result.sections;
                        if (mySeq != seq) return;
                        if (!q.equals(query.trim())) return;
                        if (!done && (sections == null
                                || sections.isEmpty())) return;
                        if (done) {
                            // Bendera Api bila ada; tanpa itu,
                            // hasil kosong total tidak diklaim
                            // pasti "tidak ada hasil".
                            searchIncomplete = result.incomplete
                                    || result.failed
                                    || sections == null
                                    || sections.isEmpty();
                            if (sections != null) {
                                for (Api.Section sec : sections) {
                                    if (Ui.incompleteFlag(sec)) {
                                        searchIncomplete = true;
                                    }
                                }
                            }
                        }
                        lastSections = sections;
                        lastQuery = q;
                        renderSections(sections, q);
                    })));
        }

        private void renderSections(List<Api.Section> sections, String q) {
            showingResults = true;
            if (results == null) return;
            results.removeAllViews();
            List<Api.Section> usable = new ArrayList<>();
            if (sections != null) {
                for (Api.Section s : sections) {
                    if (s == null) continue;
                    List<Api.Item> items = cleanItems(s.items);
                    if (!items.isEmpty()) {
                        Api.Section copy = new Api.Section(
                                nz(s.title), nz(s.subtitle), items);
                        copy.moreBrowseId = nz(s.moreBrowseId);
                        copy.moreParams = nz(s.moreParams);
                        copy.videoShelf = s.videoShelf;
                        usable.add(copy);
                    }
                }
            }
            if (usable.isEmpty()) {
                results.addView(Ui.empty(host,
                        searchIncomplete
                                ? "Pencarian belum bisa dimuat. "
                                        + "Periksa koneksi lalu "
                                        + "coba lagi."
                                : "Tidak ada hasil untuk \""
                                        + q + "\".",
                        () -> {
                            Api.invalidatePageCache("search|");
                            doSearch(q);
                        }));
                return;
            }
            if (searchIncomplete) {
                results.addView(Ui.empty(host,
                        "Sebagian hasil belum bisa dimuat. "
                                + "Yang tampil belum tentu semuanya.",
                        () -> {
                            Api.invalidatePageCache("search|");
                            doSearch(q);
                        }));
            }
            for (Api.Section section : usable) {
                results.addView(resultSection(section, q));
            }
        }

        /**
         * Section hasil Cari (Denny): lagu/episode maks 5
         * baris; kartu/artis/playlist/podcast maks 2x2;
         * tulisan "Lihat Semua" sejajar judul di kanan,
         * klik membuka semua hasil pencarian section itu.
         */
        private View resultSection(Api.Section section, String q) {
            Context ctx = host.ctx();
            LinearLayout wrap = col(ctx);
            LinearLayout.LayoutParams wlp = lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            wlp.topMargin = dp(host, 26);
            wrap.setLayoutParams(wlp);
            String title = nz(section.title).isEmpty()
                    ? "Hasil" : section.title;
            wrap.addView(searchSectionHead(title,
                    () -> openAllResults(section, q)));

            List<Api.Item> items = section.items;
            boolean songSection = title.equalsIgnoreCase("Lagu")
                    || title.equalsIgnoreCase("Episode")
                    || allSongs(items);
            boolean artistSection = title.equalsIgnoreCase("Artis");
            if (songSection) {
                List<Api.Item> shown = songItemsOf(items);
                int limit = Math.min(5, shown.size());
                for (int i = 0; i < limit; i++) {
                    final Api.Item item = shown.get(i);
                    View rowView = Ui.songRow(host, item, shown, true);
                    rowView.setOnClickListener(v -> {
                        addRecentSearch(ctx, item);
                        host.playItem(item, shown);
                    });
                    wrap.addView(rowView);
                }
            } else {
                wrap.addView(cardGrid2x2(items, artistSection,
                        Math.min(4, items.size())));
            }
            return wrap;
        }

        private List<Api.Item> songItemsOf(List<Api.Item> items) {
            List<Api.Item> songs = new ArrayList<>();
            for (Api.Item i : items) {
                if ("song".equals(i.kind)
                        && !nz(i.videoId).isEmpty()) songs.add(i);
            }
            return songs.isEmpty() ? items : songs;
        }

        private View searchSectionHead(String title, Runnable click) {
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            LinearLayout head = row(ctx);
            head.setPadding(dp(host, 20), 0, dp(host, 20), dp(host, 12));
            TextView t = Ui.oneLine(Ui.text(ctx, title, 22, true, p.text));
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setIncludeFontPadding(false);
            head.addView(t, new LinearLayout.LayoutParams(0,
                    dp(host, 34), 1f));
            head.addView(Ui.sectionChevron(host, click));
            return head;
        }

        /** Grid kartu 2 kolom; maks 4 = 2x2 di depan. */
        private View cardGrid2x2(List<Api.Item> items, boolean round,
                                 int limit) {
            Context ctx = host.ctx();
            LinearLayout wrap = col(ctx);
            int screenWDp = Math.round(ctx.getResources()
                    .getDisplayMetrics().widthPixels
                    / ctx.getResources().getDisplayMetrics().density);
            int cardWDp = (screenWDp - 40 - 14) / 2;
            int shown = Math.min(limit, items.size());
            for (int i = 0; i < shown; i += 2) {
                LinearLayout rowView = row(ctx);
                rowView.setGravity(Gravity.TOP);
                rowView.setPadding(dp(host, 20), 0, dp(host, 20), 0);
                LinearLayout.LayoutParams rowLp = lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rowLp.topMargin = dp(host, 18);
                rowView.setLayoutParams(rowLp);
                for (int c = 0; c < 2 && i + c < shown; c++) {
                    final Api.Item item = items.get(i + c);
                    View card = Ui.itemCard(host, item, round, cardWDp);
                    card.setOnClickListener(v -> {
                        addRecentSearch(ctx, item);
                        host.openItem(item);
                    });
                    LinearLayout.LayoutParams clp =
                            (LinearLayout.LayoutParams)
                                    card.getLayoutParams();
                    if (c > 0) clp.leftMargin = dp(host, 14);
                    rowView.addView(card);
                }
                wrap.addView(rowView);
            }
            return wrap;
        }

        /** Semua hasil pencarian section yang diklik simbolnya. */
        private void openAllResults(Api.Section section, String q) {
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            String title = nz(section.title).isEmpty()
                    ? "Hasil" : section.title;
            boolean songSection = title.equalsIgnoreCase("Lagu")
                    || title.equalsIgnoreCase("Episode")
                    || allSongs(section.items);
            boolean artistSection = title.equalsIgnoreCase("Artis");
            final int mySeq = ++allSeq;
            results.removeAllViews();
            LinearLayout head = row(ctx);
            head.setPadding(dp(host, 20), dp(host, 14),
                    dp(host, 20), dp(host, 10));
            View allBack = Ui.topGlassCircle(host,
                    Ui.IconView.CHEVRON_LEFT,
                    v -> renderSections(lastSections, lastQuery));
            Ui.a11y(allBack, "Kembali ke hasil pencarian", null);
            head.addView(allBack);
            TextView t = Ui.oneLine(Ui.text(ctx, title, 28, true, p.text));
            LinearLayout.LayoutParams tlp = weightLp();
            tlp.leftMargin = dp(host, 14);
            head.addView(t, tlp);
            results.addView(head);
            LinearLayout body = col(ctx);
            results.addView(body);
            renderAllBody(body, section.items, songSection,
                    artistSection);
            // Ambil semua hasil section ini dari server
            // (continuation), gabung tanpa duplikat.
            Ui.io(() -> {
                List<Api.Item> fetched = new ArrayList<>();
                boolean fetchIncomplete = false;
                try {
                    Api.GridResult grid =
                            Api.searchSectionAllResult(q, title);
                    fetched = grid.items;
                    fetchIncomplete = grid.incomplete
                            || grid.failed;
                } catch (Throwable ignored) {
                    fetchIncomplete = true;
                }
                final boolean incompleteAll = fetchIncomplete;
                final List<Api.Item> all = mergeItems(
                        fetched, section.items);
                Ui.main(() -> {
                    if (mySeq != allSeq) return;
                    if (!q.equals(query.trim())) return;
                    renderAllBody(body, all, songSection,
                            artistSection);
                    boolean grew = all.size()
                            > section.items.size();
                    if (!grew || incompleteAll) {
                        // Halaman lanjutan kosong/gagal tidak
                        // diam-diam dianggap sudah semuanya.
                        body.addView(Ui.empty(host,
                                "Hasil lanjutan belum bisa "
                                        + "dimuat. Yang tampil "
                                        + "belum tentu semuanya.",
                                () -> {
                                    Api.invalidatePageCache(
                                            "search-all|");
                                    openAllResults(section, q);
                                }));
                    }
                });
            });
        }

        private List<Api.Item> mergeItems(List<Api.Item> first,
                                          List<Api.Item> second) {
            List<Api.Item> out = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            List<List<Api.Item>> both = new ArrayList<>();
            both.add(first);
            both.add(second);
            for (List<Api.Item> list : both) {
                if (list == null) continue;
                for (Api.Item i : list) {
                    if (i == null || nz(i.title).isEmpty()) continue;
                    String id = !nz(i.videoId).isEmpty() ? i.videoId
                            : !nz(i.browseId).isEmpty() ? i.browseId
                            : i.title;
                    if (seen.add(id)) out.add(i);
                }
            }
            return out;
        }

        private void renderAllBody(LinearLayout body,
                                   List<Api.Item> items,
                                   boolean songSection,
                                   boolean artistSection) {
            Context ctx = host.ctx();
            body.removeAllViews();
            if (items == null || items.isEmpty()) {
                body.addView(Ui.empty(host, "Tidak ada hasil.", null));
                return;
            }
            if (songSection) {
                List<Api.Item> shown = songItemsOf(items);
                for (Api.Item item : items) {
                    View rowView = Ui.songRow(host, item, shown, true);
                    rowView.setOnClickListener(v -> {
                        addRecentSearch(ctx, item);
                        if (Ui.isSongItem(item)) {
                            host.playItem(item, shown);
                        } else {
                            host.openItem(item);
                        }
                    });
                    body.addView(rowView);
                }
            } else {
                body.addView(cardGrid2x2(items, artistSection,
                        items.size()));
            }
        }

        private boolean allSongs(List<Api.Item> items) {
            if (items.isEmpty()) return false;
            for (Api.Item i : items) {
                if (!"song".equals(i.kind)) return false;
            }
            return true;
        }
    }
}
