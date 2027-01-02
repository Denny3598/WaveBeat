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

import java.text.BreakIterator;
import java.text.Collator;
import java.text.DateFormatSymbols;
import java.text.SimpleDateFormat;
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

    private static void heading(View v) {
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            v.setAccessibilityHeading(true);
        }
    }

    /** Aksi tahan lama bisa dijangkau TalkBack dengan nama. */
    private static void longPressA11y(final View v,
                                      final String label,
                                      final Runnable longAction) {
        v.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(
                    View host,
                    android.view.accessibility
                            .AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.addAction(new android.view.accessibility
                        .AccessibilityNodeInfo.AccessibilityAction(
                        android.view.accessibility
                                .AccessibilityNodeInfo
                                .ACTION_LONG_CLICK, label));
            }

            @Override
            public boolean performAccessibilityAction(View host,
                    int action, android.os.Bundle args) {
                if (action == android.view.accessibility
                        .AccessibilityNodeInfo.ACTION_LONG_CLICK) {
                    longAction.run();
                    return true;
                }
                return super.performAccessibilityAction(
                        host, action, args);
            }
        });
    }

    /** Perbandingan alami: "Playlist 2" sebelum "Playlist 10". */
    private static int naturalCompare(Collator collator,
                                      String a, String b) {
        String x = nz(a), y = nz(b);
        int i = 0, j = 0;
        while (i < x.length() && j < y.length()) {
            char cx = x.charAt(i), cy = y.charAt(j);
            if (Character.isDigit(cx) && Character.isDigit(cy)) {
                int i2 = i, j2 = j;
                while (i2 < x.length()
                        && Character.isDigit(x.charAt(i2))) i2++;
                while (j2 < y.length()
                        && Character.isDigit(y.charAt(j2))) j2++;
                String nx = x.substring(i, i2)
                        .replaceFirst("^0+(?!$)", "");
                String ny = y.substring(j, j2)
                        .replaceFirst("^0+(?!$)", "");
                if (nx.length() != ny.length()) {
                    return nx.length() - ny.length();
                }
                int c = nx.compareTo(ny);
                if (c != 0) return c;
                i = i2;
                j = j2;
            } else {
                int c = collator.compare(
                        String.valueOf(cx), String.valueOf(cy));
                if (c != 0) return c;
                i++;
                j++;
            }
        }
        return (x.length() - i) - (y.length() - j);
    }

    /** Huruf awal utuh (grapheme), bukan potongan surrogate. */
    private static String firstGrapheme(String s) {
        String t = nz(s).trim();
        if (t.isEmpty()) return "?";
        BreakIterator it = BreakIterator.getCharacterInstance();
        it.setText(t);
        int end = it.next();
        String first = end > 0 ? t.substring(0, end)
                : t.substring(0, 1);
        return first.toUpperCase(Locale.ROOT);
    }

    /** Locale bahasa aplikasi untuk tanggal/kolasi. */
    private static Locale appLocale(Host host) {
        return new Locale(Lang.code(host.ctx()));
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
            String name = nz(host.accountName()).trim();
            if (!name.isEmpty()) {
                TextView initial = Ui.text(ctx,
                        firstGrapheme(name), sizeDp * 0.42f,
                        true, p.muted);
                initial.setGravity(Gravity.CENTER);
                wrap.addView(initial, Ui.centered(
                        dp(host, sizeDp), dp(host, sizeDp)));
            } else {
                Ui.IconView icon = new Ui.IconView(ctx,
                        Ui.IconView.PERSON);
                icon.setIconColor(p.muted);
                wrap.addView(icon, Ui.centered(
                        dp(host, sizeDp * 0.58f),
                        dp(host, sizeDp * 0.58f)));
            }
        }
        wrap.setLayoutParams(lp(dp(host, sizeDp), dp(host, sizeDp)));
        Ui.ripple(wrap, 999, host.dark());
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
        return subPageHeader(host, title, titleSp, onBack, onSort,
                null, true);
    }

    private static View subPageHeader(final Host host, String title,
                                      float titleSp,
                                      View.OnClickListener onBack,
                                      View.OnClickListener onSort,
                                      boolean largeCircles) {
        return subPageHeader(host, title, titleSp, onBack, onSort,
                null, largeCircles);
    }

    private static View subPageHeader(final Host host, String title,
                                      float titleSp,
                                      View.OnClickListener onBack,
                                      View.OnClickListener onSort,
                                      View.OnClickListener onPlus) {
        return subPageHeader(host, title, titleSp, onBack, onSort,
                onPlus, true);
    }

    private static View subPageHeader(final Host host, String title,
                                      float titleSp,
                                      View.OnClickListener onBack,
                                      View.OnClickListener onSort,
                                      View.OnClickListener onPlus,
                                      boolean largeCircles) {
        Context ctx = host.ctx();
        Ui.P p = Ui.palette(host.dark());
        LinearLayout wrap = col(ctx);
        LinearLayout head = row(ctx);
        head.setPadding(dp(host, 20), host.insetTop() + dp(host, 10),
                dp(host, 20), dp(host, 6));
        // Denny v1.24: lingkaran header Lihat Semua sama
        // tinggi kolom pencarian (48dp). Riwayat bukan
        // halaman Lihat Semua, tetap 45dp seperti semula.
        int circleDp = largeCircles
                ? Ui.TAB_HEADER_CIRCLE_DP : 45;
        View back = Ui.topGlassCircle(host,
                Ui.IconView.CHEVRON_LEFT, onBack, circleDp);
        Ui.a11y(back, "Kembali", null);
        head.addView(back);
        head.addView(new View(ctx), weightLp());
        if (onPlus != null) {
            // Denny: Playlist baru bukan kartu lagi; tombol +
            // di kiri tombol urutkan kanan atas Lihat semua.
            View plus = Ui.topGlassCircle(host,
                    Ui.IconView.PLUS, onPlus, circleDp);
            plus.setContentDescription("Playlist baru");
            head.addView(plus);
            // Pasangan +/sortir header lebih dekat seperti
            // mock revisi: spacer 5dp + inset visual
            // 1,5dp tiap tombol = celah visual ~8dp.
            View spacer = new View(ctx);
            head.addView(spacer, lp(dp(host, largeCircles ? 8 : 5), 1));
        }
        if (onSort != null) {
            View sort = Ui.topGlassCircle(host,
                    Ui.IconView.SORT, onSort, circleDp);
            sort.setTag("sortBtn");
            Ui.a11y(sort, "Urutkan", null);
            head.addView(sort);
            View spacer = new View(ctx);
            head.addView(spacer, lp(dp(host, 10), 1));
        }
        head.addView(avatarView(host, largeCircles ? Ui.TAB_HEADER_CIRCLE_DP : 38));
        wrap.addView(head);
        TextView t = Ui.oneLine(Ui.text(ctx, title, titleSp, true, p.text));
        t.setTag(Ui.STICKY_SCROLL_AWAY_TAG);
        heading(t);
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
        Ui.rippleWhite(btn, 999);
        btn.setOnClickListener(v -> SongMenu.openLogin(host));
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
        heading(t);
        if (onAction != null) {
            t.setOnClickListener(onAction);
            if (action != null) {
                Ui.a11y(t, action + " " + title, null);
            }
        }
        head.addView(t, weightLp());
        if (action != null && onAction != null) {
            TextView a = Ui.text(ctx, action, 16, false, p.text);
            a.setTag("seeAll");
            Ui.prepareSeeAll(a, host.dark());
            Ui.a11y(a, action + " " + title, null);
            a.setOnClickListener(onAction);
            head.addView(a, Ui.seeAllLayoutParams(ctx));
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
            if (Ui.isSongItem(item)) {
                longPressA11y(card, "Menu lagu",
                        () -> host.songMenuLong(item.toSong()));
                card.setOnLongClickListener(v -> {
                    host.songMenuLong(item.toSong());
                    return true;
                });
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

    /** Kartu aksi server "Playlist baru" (bukan playlist
     *  nyata). Playlist asli bernama sama TIDAK dibuang:
     *  kartu aksi tidak punya identitas playlist. */
    private static boolean isNewPlaylistCard(Api.Item i) {
        if (i == null) return false;
        if (!nz(i.playlistId).isEmpty()
                || !nz(i.browseId).isEmpty()
                || i.ownedKnown) {
            return false;
        }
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
            // Podcast asli bernama "Tambah podcast" jangan
            // dibuang: kartu aksi tidak punya identitas.
            if ((t.equalsIgnoreCase("Tambah podcast")
                    || t.equalsIgnoreCase("Add podcast"))
                    && nz(i.browseId).isEmpty()
                    && nz(i.playlistId).isEmpty()
                    && nz(i.videoId).isEmpty()) continue;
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
        // Halaman tab di bawah overlay: bergeser 25% +
        // meredup selagi overlay meluncur masuk.
        final View under;
        boolean open = false;
        private int gen = 0;

        Overlay(Host host, View under) {
            this.host = host;
            this.under = under;
            root = new FrameLayout(host.ctx());
            root.setBackgroundColor(Ui.palette(host.dark()).bg);
            root.setVisibility(View.GONE);
        }

        /** Show a fresh scroll page; returns its content column. */
        LinearLayout show() {
            Context ctx = host.ctx();
            boolean wasOpen = open;
            gen++;
            root.animate().cancel();
            root.removeAllViews();
            root.setOnClickListener(null);
            ScrollView scroll = new Ui.StickyScrollView(ctx);
            scroll.setVerticalScrollBarEnabled(false);
            LinearLayout content = col(ctx);
            content.setPadding(0, 0, 0, bottomPad(host));
            scroll.addView(content);
            root.addView(scroll, Ui.matchParent());
            host.registerScroll(scroll);
            root.setVisibility(View.VISIBLE);
            root.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            scroll.scrollTo(0, 0);
            open = true;
            if (wasOpen) {
                // Isi diganti di halaman yang sama:
                // bukan masuk halaman baru, tanpa animasi.
                root.setAlpha(1f);
                root.setTranslationX(0f);
            } else {
                // Masuk seperti subhalaman Pengaturan
                // (Beta v1.29.32).
                Ui.pageEnter(ctx, root, null, null, under);
            }
            return content;
        }

        void hide() {
            if (!open) return;
            open = false;
            final int myGen = ++gen;
            // Selama animasi keluar: tidak menerima sentuhan
            // (root menelan klik) dan tidak terjangkau
            // TalkBack; end-action batal tidak menghapus
            // overlay baru yang dibuka sesudahnya.
            root.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            Ui.disableTouchRecursive(root);
            root.setClickable(true);
            root.setOnClickListener(v -> {});
            Ui.pageExit(host.ctx(), root, null, () -> {
                if (myGen != gen) return;
                root.setVisibility(View.GONE);
                root.removeAllViews();
                root.setAlpha(1f);
                root.setTranslationX(0);
                root.setOnClickListener(null);
            }, under);
        }

        void hideNow() {
            gen++;
            open = false;
            root.animate().cancel();
            root.setVisibility(View.GONE);
            root.removeAllViews();
            root.setAlpha(1f);
            root.setTranslationX(0);
            root.setOnClickListener(null);
            Ui.pageUnderReset(null, under);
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
                e.videoId = cleanStatText(o.optString("videoId"));
                e.title = cleanStatText(o.optString("title"));
                e.artist = InnerTube.cleanArtistText(
                        cleanStatText(o.optString("artist")),
                        o.optString("artistId"));
                e.thumbnail = cleanStatText(
                        o.optString("thumbnail"));
                e.ts = o.optLong("ts");
                double sec = o.optDouble("playedSec", 0);
                // NaN/Infinity/negatif/raksasa tidak boleh
                // merusak total statistik.
                e.playedSec = Double.isNaN(sec)
                        || Double.isInfinite(sec) ? 0
                        : Math.max(0, Math.min(sec, 86400));
                out.add(e);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static String cleanStatText(String s) {
        String t = nz(s).trim();
        if (t.equalsIgnoreCase("null")) return "";
        return t.length() > 300 ? t.substring(0, 300) : t;
    }

    /** Awal periode: minggu mengikuti hari pertama locale
     *  bahasa aplikasi, bulan dari tanggal 1. */
    private static Calendar statPeriodStart(Host host, int period) {
        Calendar cal = Calendar.getInstance(appLocale(host));
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (period == 1) {
            cal.set(Calendar.DAY_OF_MONTH, 1);
        } else if (period == 0) {
            int first = cal.getFirstDayOfWeek();
            int dow = cal.get(Calendar.DAY_OF_WEEK);
            cal.add(Calendar.DAY_OF_YEAR,
                    -((dow - first + 7) % 7));
        }
        return cal;
    }

    private static String statPeriodRange(Host host, int period,
                                          int eventCount) {
        if (period == 2) {
            return eventCount >= 1000
                    ? "1.000 lagu terakhir tercatat"
                    : "Semua catatan di perangkat ini";
        }
        Calendar from = statPeriodStart(host, period);
        Calendar to = (Calendar) from.clone();
        if (period == 1) {
            to.add(Calendar.MONTH, 1);
            to.add(Calendar.DAY_OF_YEAR, -1);
        } else {
            to.add(Calendar.DAY_OF_YEAR, 6);
        }
        SimpleDateFormat fmt = new SimpleDateFormat(
                "d MMM", appLocale(host));
        return fmt.format(from.getTime()) + " \u2013 "
                + fmt.format(to.getTime());
    }

    /** period: 0 minggu ini, 1 bulan ini, 2 semua.
     *  Event ts=0 (seed riwayat lama) hanya masuk "Semua";
     *  event masa depan tidak masuk periode berjalan. */
    private static List<StatEvent> statPeriod(Host host,
                                              List<StatEvent> all,
                                              int period) {
        if (period == 2) return all;
        long from = statPeriodStart(host, period)
                .getTimeInMillis();
        long now = System.currentTimeMillis();
        List<StatEvent> out = new ArrayList<>();
        for (StatEvent e : all) {
            if (e.ts >= from && e.ts <= now + 5 * 60 * 1000L) {
                out.add(e);
            }
        }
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

    /** Detik -> "24 jam 36 mnt" / "1 jam" / "36 mnt" /
     *  "<1 mnt" (3.599 detik = 1 jam, bukan 1 jam 0 mnt). */
    private static String fmtJamMnt(double sec) {
        if (sec > 0 && sec < 30) return "<1 mnt";
        long mnt = Math.round(sec / 60.0);
        if (mnt < 60) return mnt + " mnt";
        long jam = mnt / 60;
        long sisa = mnt % 60;
        return sisa == 0 ? jam + " jam"
                : jam + " jam " + sisa + " mnt";
    }

    /** Detik -> "3,4 jam" (>= 1 jam) / "36 mnt" / "<1 mnt". */
    private static String fmtJamDesimal(double sec) {
        if (sec > 0 && sec < 30) return "<1 mnt";
        if (sec < 3570) return Math.round(sec / 60.0) + " mnt";
        double jam = sec / 3600.0;
        String s = String.format(Locale.ROOT, "%.1f", jam)
                .replace('.', ',');
        if (s.endsWith(",0")) s = s.substring(0, s.length() - 2);
        return s + " jam";
    }

    private static GradientDrawable statGradient(float radiusPx) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF5B21B6, 0xFFA21CAF, 0xFFBE185D});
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
        private final Map<String, View> heads = new HashMap<>();
        private LinearLayout contentCol;
        private View headerView;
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
        private LinearLayout localSavedWrap;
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

            ScrollView scroll = new Ui.StickyScrollView(ctx);
            scroll.setVerticalScrollBarEnabled(false);
            LinearLayout content = col(ctx);
            contentCol = content;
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
                    Ui.IconView.CLOCK, v -> openHistory(),
                    Ui.TAB_HEADER_CIRCLE_DP);
            LinearLayout.LayoutParams historyLp =
                    (LinearLayout.LayoutParams)
                            historyBtn.getLayoutParams();
            historyLp.rightMargin = -dp(host, 4);
            historyBtn.setLayoutParams(historyLp);
            headerView = libraryHeader(historyBtn);
            content.addView(headerView);
            Ui.stickyHeaderButtons(headerView);
            // Isi Perpus memudar/tertutup bersih di bawah
            // header menetap, persis Pencarian (mock GIF
            // Denny): header di luar kolom pudar.
            Ui.TopFadeColumn fadeBody =
                    new Ui.TopFadeColumn(ctx, p.bg);
            content.addView(fadeBody);

            loginWrap = col(ctx);
            fadeBody.addView(loginWrap);

            // Satu kartu Statistik dengar di atas Playlist.
            statsWrap = col(ctx);
            fadeBody.addView(statsWrap);

            for (final LibSection sec : LIB_SECTIONS) {
                LinearLayout wrap = col(ctx);
                LinearLayout.LayoutParams wlp = lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                wlp.topMargin = dp(host, 26);
                wrap.setLayoutParams(wlp);
                View head = sectionHead(host, sec.label,
                        "Lihat Semua", v -> openSection(sec));
                heads.put(sec.key, head);
                wrap.addView(head);
                LinearLayout body = col(ctx);
                bodies.put(sec.key, body);
                wrap.addView(body);
fadeBody.addView(wrap);
            }

            localSavedWrap = col(ctx);
            fadeBody.addView(localSavedWrap);

            favoritesWrap = col(ctx);
            fadeBody.addView(favoritesWrap);

            overlay = new Overlay(host, scroll);
            // Pull-to-refresh first so its indicator sits under overlay.
            Ui.pullRefresh(host, scroll, () -> refresh(true));
            root.addView(overlay.root, Ui.matchParent());
            host.registerScroll(scroll);

            renderAll();
            ensureLoad();
        }

        /** "Lihat Semua" hanya bila memang ada yang belum
         *  terlihat di depan (atau Playlist untuk tombol +). */
        private void updateSeeAll(LibSection sec, boolean show) {
            View head = heads.get(sec.key);
            if (head == null) return;
            View action = findTaggedView(head, "seeAll");
            if (action != null) {
                action.setVisibility(show
                        ? View.VISIBLE : View.GONE);
            }
        }

        private View findTaggedView(View v, String tag) {
            if (tag.equals(v.getTag())) return v;
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View found = findTaggedView(
                            g.getChildAt(i), tag);
                    if (found != null) return found;
                }
            }
            return null;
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
            renderLocalSaved();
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
                boolean hasSaved = saved != null && !saved.isEmpty();
                if (hasSaved) {
                    body.addView(cardShelf(host, saved, false,
                            null, 12));
                }
                // Discovery tetap terjangkau walau sudah ada
                // podcast tersimpan.
                if (podcastShelves == null) {
                    if (!hasSaved) {
                        if (podcastFailed
                                && !AudioFx.isOfflineMode(
                                        host.ctx())) {
                            body.addView(Ui.empty(host,
                                    "Podcast belum bisa dimuat. "
                                            + "Periksa koneksi lalu "
                                            + "coba lagi.",
                                    () -> retryPodcast()));
                        } else {
                            body.addView(mutedBlock(host,
                                    AudioFx.isOfflineMode(host.ctx())
                                            ? "Mode offline aktif."
                                            : "Memuat podcast…"));
                        }
                    }
                    fetchPodcast();
                    updateSeeAll(sec, hasSaved
                            && saved.size() > 12);
                } else if (podcastShelves.isEmpty()) {
                    if (!hasSaved) {
                        body.addView(Ui.empty(host,
                                podcastFailed
                                        ? "Podcast belum bisa "
                                                + "dimuat. Periksa "
                                                + "koneksi lalu coba lagi."
                                        : sec.empty,
                                podcastFailed
                                        ? () -> retryPodcast() : null));
                    }
                    updateSeeAll(sec, hasSaved
                            && saved.size() > 12);
                } else {
                    int shown = 0;
                    boolean more = podcastShelves.size() > 2
                            || (hasSaved && saved.size() > 12);
                    for (Api.Section sh : podcastShelves) {
                        if (sh.items != null
                                && sh.items.size() > 12) {
                            more = true;
                        }
                        if (shown >= 2) continue;
                        body.addView(sectionHead(host, sh.title,
                                null, null));
                        body.addView(cardShelf(host, sh.items,
                                false, null, 12));
                        shown++;
                    }
                    updateSeeAll(sec, more);
                }
                return;
            }
            if (!loggedIn()) {
                updateSeeAll(sec, false);
                body.addView(mutedBlock(host,
                        "Masuk untuk melihat " + sec.label + " dari akunmu."));
                return;
            }
            List<Api.Item> items = cache.get(sec.key);
            if (items == null) {
                updateSeeAll(sec, "playlist".equals(sec.key));
                body.addView(mutedBlock(host,
                        AudioFx.isOfflineMode(host.ctx())
                                ? "Mode offline aktif. Lagu unduhan "
                                        + "ada di Pengaturan > "
                                        + "Unduhan offline."
                                : "Memuat…"));
            } else {
                List<Api.Item> visible = visibleItems(sec, items);
                updateSeeAll(sec, visible.size() > 12
                        || incompleteKeys.contains(sec.key)
                        || "playlist".equals(sec.key));
                if (visible.isEmpty()) {
                    body.addView(mutedBlock(host, sec.empty));
                } else {
                    body.addView(cardShelf(host, visible, sec.round,
                            null, 12));
                }
                if (incompleteKeys.contains(sec.key)
                        && !visible.isEmpty()) {
                    TextView note = Ui.text(host.ctx(),
                            "Sebagian " + sec.label
                                    + " belum bisa dimuat. "
                                    + "Ketuk untuk coba lagi.",
                            13.5f, false,
                            Ui.palette(host.dark()).muted);
                    note.setPadding(dp(host, 20), dp(host, 6),
                            dp(host, 20), dp(host, 2));
                    Ui.a11y(note, "Sebagian " + sec.label
                            + " belum bisa dimuat, ketuk untuk "
                            + "coba lagi", null);
                    Ui.ripple(note, 12, host.dark());
                    note.setOnClickListener(v -> {
                        cache.remove(sec.key);
                        fetch(sec, null);
                        renderSection(sec);
                    });
                    body.addView(note);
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

        /** Album/artis/playlist/podcast yang disimpan
         *  lokal di Detail (tanpa akun / simpanan HP ini)
         *  bisa dibuka lagi dari Perpus (L1). Hanya
         *  simpanan pemilik sekarang yang tampil. */
        private void renderLocalSaved() {
            if (localSavedWrap == null) return;
            localSavedWrap.removeAllViews();
            try {
                JSONObject saved = new JSONObject(
                        NativeData.getRaw(host.ctx(),
                                "__saved_pages__", "{}"));
                JSONObject meta = new JSONObject(
                        NativeData.getRaw(host.ctx(),
                                "__saved_pages_meta__", "{}"));
                String name = nz(host.accountName());
                boolean in = loggedIn();
                List<Api.Item> items = new ArrayList<>();
                java.util.Iterator<String> keys = meta.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    if (!saved.optBoolean(key, false)) continue;
                    boolean mine = in
                            ? (key.startsWith("akun-nama:"
                                            + name + "\u0001")
                                    || key.contains(":" + name
                                            + "\u0001"))
                            : key.startsWith("lokal\u0001");
                    if (!mine) continue;
                    JSONObject m = meta.optJSONObject(key);
                    if (m == null) continue;
                    Api.Item item = new Api.Item();
                    item.kind = m.optString("kind", "album");
                    item.browseId = m.optString("browseId");
                    item.playlistId = m.optString("playlistId");
                    item.albumId = m.optString("albumId");
                    item.title = m.optString("title");
                    item.subtitle = m.optString("subtitle");
                    item.thumbnail = m.optString("thumbnail");
                    item.artistId = m.optString("artistId");
                    item.artist = InnerTube.cleanArtistText(
                            m.optString("artist"), item.artistId);
                    item.albumId = m.optString("albumId");
                    item.album = InnerTube.cleanAlbumText(
                            m.optString("album"), item.albumId);
                    item.displayArtist =
                            InnerTube.cleanDisplayArtistText(
                                    m.optString("displayArtist"),
                                    item.artistId);
                    if (item.title.isEmpty()) continue;
                    if (item.browseId.isEmpty()
                            && item.playlistId.isEmpty()
                            && item.albumId.isEmpty()) continue;
                    items.add(item);
                }
                if (items.isEmpty()) return;
                LinearLayout wrap = col(host.ctx());
                LinearLayout.LayoutParams wlp = lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                wlp.topMargin = dp(host, 26);
                wrap.setLayoutParams(wlp);
                wrap.addView(sectionHead(host,
                        "Tersimpan di HP Ini", null, null));
                wrap.addView(cardShelf(host, items, false,
                        null, 12));
                localSavedWrap.addView(wrap);
            } catch (Throwable ignored) {}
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
                    if (gen != generation) {
                        // Generasi lama: jangan matikan
                        // loading / bersihkan waiter baru.
                        return;
                    }
                    podcastLoading = false;
                    podcastShelves = result;
                    podcastFailed = failed || result == null;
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
            if (AudioFx.isOfflineMode(host.ctx())) {
                // Mode offline: jangan jaringan.
                if (done != null) done.run();
                return;
            }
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
                    if (gen != generation) {
                        // Generasi lama: jangan sentuh
                        // loading/waiter generasi baru.
                        return;
                    }
                    loading.remove(sec.key);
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

        @Override public boolean handleBack() {
            if (overlay != null && overlay.open) {
                overlay.hide();
                return true;
            }
            return false;
        }

        @Override public void onShow() {
            if (!built) { build(); return; }
            // Akun dicek SEBELUM tema/foto: rebuild karena
            // foto tidak boleh menampilkan cache akun lama
            // pada kunjungan pertama akun baru.
            String acc = nz(host.accountKey());
            boolean accountChanged = lastAccount != null
                    && !acc.equals(lastAccount);
            lastAccount = acc;
            if (lastLoggedIn == null || lastLoggedIn != loggedIn()
                    || accountChanged) {
                generation++;
                loading.clear();
                waiters.clear();
                podcastWaiters.clear();
                cache.clear();
                incompleteKeys.clear();
                podcastShelves = null;
                podcastLoading = false;
                podcastFailed = false;
                newPlaylistItem = null;
                if (overlay != null) overlay.hideNow();
                if (builtDark != host.dark()) {
                    build();
                } else {
                    builtPhoto = nz(host.accountPhoto());
                    replaceHeader();
                    renderAll();
                }
                ensureLoad();
                return;
            }
            if (builtDark != host.dark()) {
                build(); // tema berubah: warna tertanam
                return;
            }
            if (!builtPhoto.equals(nz(host.accountPhoto()))) {
                // Foto saja berubah: segarkan header saja,
                // overlay/scroll/fokus tidak hilang.
                builtPhoto = nz(host.accountPhoto());
                replaceHeader();
            }
            renderStatsCard();
            renderLocalSaved();
            renderFavorites();
            ensureLoad();
        }

        /** Header Perpus seperti Pencarian: judul
         *  Perpustakaan ikut menetap bersama riwayat +
         *  avatar, jadi penanda scroll-away judul
         *  dibersihkan sebelum sticky didaftarkan. */
        private View libraryHeader(View historyBtn) {
            View h = Ui.header(host, "Perpustakaan", historyBtn);
            if (h instanceof android.view.ViewGroup) {
                android.view.ViewGroup g =
                        (android.view.ViewGroup) h;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View c = g.getChildAt(i);
                    if (Ui.STICKY_SCROLL_AWAY_TAG
                            .equals(c.getTag())) {
                        c.setTag(null);
                    }
                }
            }
            return h;
        }

        private void replaceHeader() {
            if (contentCol == null || headerView == null) return;
            int idx = contentCol.indexOfChild(headerView);
            if (idx < 0) return;
            View historyBtn = Ui.topGlassCircle(host,
                    Ui.IconView.CLOCK, v -> openHistory(),
                    Ui.TAB_HEADER_CIRCLE_DP);
            LinearLayout.LayoutParams historyLp =
                    (LinearLayout.LayoutParams)
                            historyBtn.getLayoutParams();
            historyLp.rightMargin = -dp(host, 4);
            historyBtn.setLayoutParams(historyLp);
            headerView = libraryHeader(historyBtn);
            contentCol.removeViewAt(idx);
            contentCol.addView(headerView, idx);
            Ui.stickyHeaderButtons(headerView);
        }

        // ---- Lihat semua ------------------------------------------------

        private boolean savedSort(String key) {
            try {
                return host.ctx().getSharedPreferences(
                        SettingsActivity.PREFS,
                        Context.MODE_PRIVATE)
                        .getBoolean("libSort_" + key, false);
            } catch (Throwable t) {
                return false;
            }
        }

        private void openSection(final LibSection sec) {
            LinearLayout content = overlay.show();
            final boolean[] sorted = {savedSort(sec.key)};
            final LinearLayout body = col(host.ctx());
            final Runnable render = () -> {
                if ("podcast".equals(sec.key)
                        && (cache.get(sec.key) == null
                                || cache.get(sec.key).isEmpty())) {
                    renderPodcastAll(sec, body, sorted[0]);
                } else {
                    renderGrid(sec, body, sorted[0]);
                }
            };
            View header = subPageHeader(host, sec.label, 28,
                    v -> overlay.hide(),
                    v -> {
                        boolean hasItems = cache.get(sec.key)
                                != null
                                && !cache.get(sec.key).isEmpty()
                                || podcastShelves != null
                                        && !podcastShelves.isEmpty();
                        if (!hasItems) {
                            host.toast("Belum ada yang bisa "
                                    + "diurutkan");
                            return;
                        }
                        sorted[0] = !sorted[0];
                        try {
                            host.ctx().getSharedPreferences(
                                    SettingsActivity.PREFS,
                                    Context.MODE_PRIVATE).edit()
                                    .putBoolean("libSort_"
                                            + sec.key, sorted[0])
                                    .apply();
                        } catch (Throwable ignored) {}
                        updateSortLabel(headerViewOf(content),
                                sorted[0]);
                        render.run();
                        host.toast(sorted[0]
                                ? "Diurutkan A–Z" : "Urutan semula");
                    },
                    "playlist".equals(sec.key)
                            ? v -> showCreatePlaylist(sec, body, sorted)
                            : null);
            content.addView(header);
            Ui.stickyHeaderButtons(header);
            updateSortLabel(header, sorted[0]);
            content.addView(body);

            // Halaman Podcast penuh: tersimpan + semua rak
            // discovery (discovery tetap terjangkau).
            if ("podcast".equals(sec.key)) {
                renderPodcastAll(sec, body, sorted[0]);
                return;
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


        private View headerViewOf(LinearLayout content) {
            return content.getChildCount() > 0
                    ? content.getChildAt(0) : null;
        }

        private void updateSortLabel(View header, boolean sorted) {
            if (header == null) return;
            View sort = findTaggedView(header, "sortBtn");
            if (sort != null) {
                Ui.a11y(sort, sorted
                        ? "Urutkan, A sampai Z aktif"
                        : "Urutkan, urutan semula", sorted);
            }
        }

        /** Lihat Semua Podcast: semua rak discovery, semua
         *  item tiap rak (grid, bukan rak terpotong 24),
         *  menunggu hasil lewat waiter, gagal = coba lagi. */
        private void renderPodcastAll(final LibSection sec,
                                      final LinearLayout body,
                                      final boolean sorted) {
            body.removeAllViews();
            List<Api.Item> saved = loggedIn()
                    ? cache.get(sec.key) : null;
            boolean hasSaved = saved != null && !saved.isEmpty();
            if (hasSaved) {
                body.addView(sectionHead(host,
                        "Podcast tersimpan", null, null));
                List<Api.Item> list = new ArrayList<>(
                        cleanItems(saved));
                if (sorted) sortItems(list);
                body.addView(podcastGrid(list));
            }
            if (AudioFx.isOfflineMode(host.ctx())) {
                if (!hasSaved) {
                    body.addView(Ui.empty(host,
                            "Mode offline aktif. Podcast butuh "
                                    + "internet.", null));
                }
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
                                renderPodcastAll(sec, body, sorted);
                            }));
                    return;
                }
                if (podcastShelves != null
                        && podcastShelves.isEmpty()
                        && !podcastLoading) {
                    if (!hasSaved) {
                        body.addView(Ui.empty(host,
                                sec.empty, null));
                    }
                    return;
                }
                body.addView(Ui.loading(host, "Memuat Podcast…"));
                fetchPodcast(() -> {
                    if (overlay.open) {
                        renderPodcastAll(sec, body, sorted);
                    }
                });
                return;
            }
            List<Api.Section> shelves =
                    new ArrayList<>(podcastShelves);
            if (sorted) {
                Collator collator = Collator.getInstance(
                        appLocale(host));
                Collections.sort(shelves, (a, b) ->
                        naturalCompare(collator, a.title, b.title));
            }
            for (Api.Section sh : shelves) {
                body.addView(sectionHead(host, sh.title, null, null));
                if (Ui.incompleteFlag(sh)) {
                    body.addView(Ui.empty(host,
                            "Sebagian podcast belum bisa dimuat.",
                            () -> {
                                podcastShelves = null;
                                podcastFailed = false;
                                Api.invalidatePageCache("podcast");
                                renderPodcastAll(sec, body, sorted);
                            }));
                }
                List<Api.Item> items = sh.items;
                if (sorted && items != null) {
                    items = new ArrayList<>(items);
                    sortItems(items);
                }
                body.addView(podcastGrid(items));
            }
        }

        private void sortItems(List<Api.Item> list) {
            Collator collator = Collator.getInstance(
                    appLocale(host));
            Collections.sort(list, (a, b) -> {
                int c = naturalCompare(collator,
                        nz(a.title), nz(b.title));
                if (c != 0) return c;
                c = naturalCompare(collator,
                        nz(a.artist), nz(b.artist));
                if (c != 0) return c;
                return nz(a.browseId).compareTo(nz(b.browseId));
            });
        }

        private int gridColumns() {
            int w = root.getWidth() > 0 ? root.getWidth()
                    : host.ctx().getResources()
                            .getDisplayMetrics().widthPixels;
            int dpW = Math.round(w / host.ctx().getResources()
                    .getDisplayMetrics().density);
            if (dpW >= 840) return 4;
            if (dpW >= 600) return 3;
            return 2;
        }

        private View podcastGrid(List<Api.Item> items) {
            LinearLayout grid = col(host.ctx());
            grid.setPadding(dp(host, 20), dp(host, 4), dp(host, 20), 0);
            int cols = gridColumns();
            int screenDp = Math.round(host.ctx().getResources()
                    .getDisplayMetrics().widthPixels
                    / host.ctx().getResources()
                            .getDisplayMetrics().density);
            int cellDp = Math.max(80,
                    (Math.min(screenDp, 1080) - 40
                            - 16 * (cols - 1)) / cols);
            List<Api.Item> list = cleanItems(items);
            for (int i = 0; i < list.size(); i += cols) {
                LinearLayout gridRow = row(host.ctx());
                gridRow.setGravity(Gravity.TOP);
                LinearLayout.LayoutParams rlp = lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = dp(host, 20);
                gridRow.setLayoutParams(rlp);
                for (int c = 0; c < cols && i + c < list.size(); c++) {
                    View cell = gridCell(list.get(i + c),
                            false, cellDp);
                    if (c > 0) {
                        LinearLayout.LayoutParams clp =
                                (LinearLayout.LayoutParams)
                                        cell.getLayoutParams();
                        clp.leftMargin = dp(host, 16);
                    }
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
            input.setTypeface(Ui.font(ctx, 400));
            input.setFilters(new android.text.InputFilter[]{
                    new android.text.InputFilter
                            .LengthFilter(100)});
            input.setImeOptions(EditorInfo.IME_ACTION_DONE);
            input.setContentDescription("Nama playlist");
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                input.setImportantForAutofill(
                        View.IMPORTANT_FOR_AUTOFILL_NO);
            }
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
            TextView privNote = Ui.text(ctx,
                    "Playlist baru dibuat privat di akunmu.",
                    13, false, pal.muted);
            privNote.setGravity(Gravity.CENTER);
            panel.addView(privNote);
            LinearLayout btns = row(ctx);
            btns.setGravity(Gravity.CENTER);
            btns.setPadding(dp(host, 16), dp(host, 4), dp(host, 16), dp(host, 14));
            final android.app.Dialog[] dlg = new android.app.Dialog[1];
            TextView cancel = Ui.text(ctx, "Batal", 15.5f, true, pal.muted);
            cancel.setGravity(Gravity.CENTER);
            cancel.setMinHeight(dp(host, 48));
            Ui.ripple(cancel, 999, host.dark());
            Ui.a11y(cancel, "Batal", null);
            cancel.setPadding(dp(host, 22), dp(host, 11), dp(host, 22), dp(host, 11));
            TextView create = Ui.text(ctx, "Buat", 15.5f, true, Color.WHITE);
            create.setGravity(Gravity.CENTER);
            create.setBackground(Ui.rounded(Ui.ACCENT, dp(host, 999)));
            create.setMinHeight(dp(host, 48));
            Ui.rippleWhite(create, 999);
            Ui.a11y(create, "Buat playlist", null);
            create.setPadding(dp(host, 26), dp(host, 11), dp(host, 26), dp(host, 11));
            LinearLayout.LayoutParams clp = lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = dp(host, 12);
            btns.addView(cancel);
            btns.addView(create, clp);
            panel.addView(btns);
            final boolean[] creating = {false};
            final Runnable doCreate = () -> {
                if (creating[0]) return;
                String title = input.getText().toString().trim()
                        .replaceAll("\\s+", " ");
                if (title.isEmpty()) {
                    host.toast("Isi nama playlist dulu");
                    return;
                }
                creating[0] = true;
                // Dialog tidak bisa ditutup selama mutasi
                // berjalan (ketuk luar / Back / Batal).
                if (dlg[0] != null) {
                    dlg[0].setCancelable(false);
                    dlg[0].setCanceledOnTouchOutside(false);
                }
                create.setEnabled(false);
                cancel.setEnabled(false);
                create.setText("Membuat…");
                // Identitas playlist lama: sukses tidak
                // diklaim hanya karena nama sama sudah ada.
                final java.util.Set<String> beforeIds =
                        new java.util.HashSet<>();
                int beforeSameName = 0;
                List<Api.Item> beforeItems = cache.get(sec.key);
                if (beforeItems != null) {
                    for (Api.Item i : beforeItems) {
                        String id = !nz(i.playlistId).isEmpty()
                                ? i.playlistId : nz(i.browseId);
                        if (!id.isEmpty()) beforeIds.add(id);
                        if (title.equalsIgnoreCase(
                                nz(i.title).trim())) {
                            beforeSameName++;
                        }
                    }
                }
                final int beforeCount = beforeSameName;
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
                            creating[0] = false;
                            if (dlg[0] != null) {
                                dlg[0].setCancelable(true);
                                dlg[0].setCanceledOnTouchOutside(
                                        true);
                            }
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
                            int sameName = 0;
                            List<Api.Item> items = cache.get(sec.key);
                            if (items != null) {
                                for (Api.Item i : items) {
                                    String id = !nz(i.playlistId)
                                            .isEmpty()
                                            ? i.playlistId
                                            : nz(i.browseId);
                                    if (!id.isEmpty()
                                            && !beforeIds.contains(id)
                                            && title.equalsIgnoreCase(
                                                    nz(i.title)
                                                            .trim())) {
                                        appears = true;
                                    }
                                    if (title.equalsIgnoreCase(
                                            nz(i.title).trim())) {
                                        sameName++;
                                    }
                                }
                            }
                            if (sameName > beforeCount) {
                                appears = true;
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
            };
            create.setOnClickListener(v -> doCreate.run());
            cancel.setOnClickListener(v -> {
                if (!creating[0] && dlg[0] != null) {
                    dlg[0].dismiss();
                }
            });
            input.setOnEditorActionListener((v, actionId, event) -> {
                doCreate.run();
                return true;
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
            Ui.ripple(btn, 999, host.dark());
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
                        incomplete ? () -> {
                            body.removeAllViews();
                            body.addView(Ui.loading(host,
                                    "Memuat " + sec.label + "…"));
                            fetch(sec, () -> renderGrid(
                                    sec, body, sorted));
                        } : null));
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
            if (sorted) sortItems(list);
            // Grid: 2 kolom HP, bertambah di layar lebar.
            int cols = gridColumns();
            int screenDp = Math.round(host.ctx().getResources()
                    .getDisplayMetrics().widthPixels
                    / host.ctx().getResources().getDisplayMetrics().density);
            int cellDp = Math.max(80,
                    (Math.min(screenDp, 1080) - 40
                            - 16 * (cols - 1)) / cols);
            LinearLayout grid = col(host.ctx());
            grid.setPadding(dp(host, 20), dp(host, 8), dp(host, 20), 0);
            for (int i = 0; i < list.size(); i += cols) {
                LinearLayout gridRow = row(host.ctx());
                gridRow.setGravity(Gravity.TOP);
                LinearLayout.LayoutParams rlp = lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = dp(host, 20);
                gridRow.setLayoutParams(rlp);
                for (int c = 0; c < cols && i + c < list.size(); c++) {
                    View cell = gridCell(list.get(i + c),
                            sec.round, cellDp);
                    if (c > 0) {
                        LinearLayout.LayoutParams clp =
                                (LinearLayout.LayoutParams)
                                        cell.getLayoutParams();
                        clp.leftMargin = dp(host, 16);
                    }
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
            Ui.rippleChild(cell, coverWrap, round ? 999 : 14,
                    host.dark());
            cell.setOnClickListener(v -> host.openItem(item));
            Ui.a11y(cell, nz(item.title) + ", "
                    + Ui.captionOf(item), null);
            // Tahan lama: lagu menu lagu, Album/Single/EP
            // menu rilisan; artis/playlist/podcast tetap
            // ketuk biasa membuka halamannya.
            if (Ui.isSongItem(item)) {
                longPressA11y(cell, "Menu lagu",
                        () -> host.songMenuLong(item.toSong()));
                cell.setOnLongClickListener(v -> {
                    host.songMenuLong(item.toSong());
                    return true;
                });
            } else if (Ui.isReleaseItem(item)) {
                longPressA11y(cell, "Menu album",
                        () -> host.albumMenuLong(item));
                cell.setOnLongClickListener(v -> {
                    host.albumMenuLong(item);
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
                            + " lagu diputar \u00b7 "
                            + (all.size() >= 1000
                                    ? "1.000 terakhir tercatat"
                                    : "di perangkat ini"),
                    14, false, 0xE6FFFFFF));
            meta.addView(sub);
            // Denny v1.24: tulisan "Lihat detail" dihapus
            // supaya baris lagu/perangkat tampil utuh;
            // seluruh kartu tetap bisa diketuk.
            bottom.addView(meta, weightLp());
            LinearLayout.LayoutParams bottomLp = lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            bottomLp.topMargin = dp(host, 16);
            card.addView(bottom, bottomLp);

            Ui.a11y(card, "Statistik dengar di perangkat ini, "
                    + fmtThousands(menit) + " menit didengarkan, "
                    + fmtThousands(all.size())
                    + " lagu diputar. Ketuk untuk lihat detail",
                    null);
            Ui.rippleWhite(card, 24);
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
            title.setTag(Ui.STICKY_SCROLL_AWAY_TAG);
            LinearLayout.LayoutParams titleLp = lp(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            titleLp.leftMargin = dp(host, 14);
            head.addView(title, titleLp);
            content.addView(head);
            Ui.stickyHeaderButtons(head);
            LinearLayout body = col(ctx);
            content.addView(body);
            renderStatsBody(body, 0);
        }

        private void renderStatsBody(LinearLayout body, int period) {
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            body.removeAllViews();
            // Lewat tengah malam saat halaman terbuka:
            // gambar ulang agar periode tidak basi.
            final int renderDay = java.util.Calendar
                    .getInstance()
                    .get(java.util.Calendar.DAY_OF_YEAR);
            body.postDelayed(() -> {
                if (overlay.open && java.util.Calendar
                        .getInstance()
                        .get(java.util.Calendar.DAY_OF_YEAR)
                                != renderDay) {
                    renderStatsBody(body, period);
                }
            }, 60_000);
            List<StatEvent> allEvents = statEvents(host);
            List<StatEvent> events = statPeriod(host, allEvents,
                    period);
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
                Ui.rippleNeutral(chip, 999, host.dark());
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
            heroTop.setGravity(Gravity.CENTER_VERTICAL);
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
            // v1.27.4 lokal (Denny): garis logo dipindah dari
            // kanan bawah ke kanan atas kartu, supaya teks
            // bawah (jumlah lagu + rentang) tampil penuh
            // tanpa kepotong. Ukuran garis sama (72x30).
            heroTop.addView(new View(ctx), weightLp());
            heroTop.addView(waveBars(host, Color.WHITE, 72, 30));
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
                    : period == 1 ? "bulan ini" : "semua catatan";
            heroBottom.addView(Ui.oneLine(Ui.text(ctx,
                    fmtThousands(events.size()) + " lagu diputar "
                            + periodWord + " \u00b7 "
                            + statPeriodRange(host, period,
                                    allEvents.size()),
                    15, false, 0xE6FFFFFF)),
                    weightLp());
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
            // Jalan menghapus statistik dari UI.
            TextView clearStats = Ui.text(ctx,
                    "Hapus statistik dengar", 15, true,
                    Ui.ACCENT);
            clearStats.setGravity(Gravity.CENTER);
            clearStats.setMinHeight(dp(host, 48));
            clearStats.setPadding(dp(host, 18), dp(host, 12),
                    dp(host, 18), dp(host, 12));
            Ui.ripple(clearStats, 12, host.dark());
            Ui.a11y(clearStats, "Hapus statistik dengar", null);
            clearStats.setOnClickListener(v ->
                    confirmClearLocal("Hapus statistik dengar?",
                            "Catatan lagu yang diputar di "
                                    + "perangkat ini dihapus. "
                                    + "Riwayat lagu tidak ikut "
                                    + "terhapus.",
                            () -> {
                                NativeData.setRaw(ctx,
                                        NativeData.KEY_PLAY_STATS,
                                        "{\"events\":[]}");
                                renderStatsCard();
                                renderStatsBody(body, period);
                                host.toast("Statistik dengar "
                                        + "dihapus");
                            }));
            LinearLayout.LayoutParams csLp = lp(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            csLp.topMargin = dp(host, 20);
            body.addView(clearStats, csLp);
        }

        /** Konfirmasi hapus data lokal (riwayat/statistik). */
        private void confirmClearLocal(String title,
                                       String message,
                                       Runnable action) {
            Context ctx = host.ctx();
            Ui.P pal = Ui.palette(host.dark());
            LinearLayout panel = SongMenu.newPanel(ctx, pal);
            TextView head = Ui.text(ctx, title, 17, true,
                    pal.text);
            head.setGravity(Gravity.CENTER);
            head.setPadding(dp(host, 16), dp(host, 14),
                    dp(host, 16), dp(host, 4));
            panel.addView(head);
            TextView msg = Ui.text(ctx, message, 14.5f, false,
                    pal.muted);
            msg.setGravity(Gravity.CENTER);
            msg.setPadding(dp(host, 20), dp(host, 4),
                    dp(host, 20), dp(host, 10));
            panel.addView(msg);
            panel.addView(SongMenu.menuRow(host,
                    Ui.IconView.TRASH, "Hapus", false, action));
            panel.addView(SongMenu.divider(ctx, pal));
            panel.addView(SongMenu.menuRow(host,
                    Ui.IconView.X, "Batal", false, () -> {}));
            SongMenu.showSheet(host, panel, true);
        }

        /** Kartu Per hari: urutan hari mengikuti locale. */
        private View statsPerHari(List<StatEvent> events) {
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            Locale locale = appLocale(host);
            int firstDay = Calendar.getInstance(locale)
                    .getFirstDayOfWeek();
            double[] perDay = new double[7];
            Calendar cal = Calendar.getInstance(locale);
            long now = System.currentTimeMillis();
            for (StatEvent e : events) {
                if (e.ts <= 0 || e.ts > now + 5 * 60 * 1000L) {
                    continue;
                }
                cal.setTimeInMillis(e.ts);
                int idx = (cal.get(Calendar.DAY_OF_WEEK)
                        - firstDay + 7) % 7;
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
            String[] shortDays = new DateFormatSymbols(locale)
                    .getShortWeekdays();
            String[] days = new String[7];
            String[] fullDays = new DateFormatSymbols(locale)
                    .getWeekdays();
            for (int i = 0; i < 7; i++) {
                int dow = ((firstDay - 1 + i) % 7) + 1;
                days[i] = shortDays[dow];
            }
            for (int i = 0; i < 7; i++) {
                LinearLayout colDay = col(ctx);
                colDay.setGravity(Gravity.CENTER_HORIZONTAL);
                TextView val = Ui.text(ctx,
                        i == maxIdx && max > 0
                                ? fmtJamDesimal(max) : "",
                        13, true, 0xFFBE185D);
                val.setGravity(Gravity.CENTER);
                colDay.addView(val);
                int hDp = perDay[i] <= 0 ? 4
                        : Math.max(14, (int) Math.round(
                                14 + 62 * perDay[i] / max));
                View bar = new View(ctx);
                bar.setBackground(i == maxIdx && max > 0
                        ? statGradient(dp(host, 10))
                        : Ui.rounded(p.dark ? 0xFF4C4470 : 0xFFC4B5FD,
                                dp(host, 10)));
                int dowFull = ((firstDay - 1 + i) % 7) + 1;
                colDay.setContentDescription(fullDays[dowFull]
                        + ", " + fmtJamMnt(perDay[i])
                        + " didengarkan");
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
                if (c != 0) return c;
                c = Double.compare(secs.get(b), secs.get(a));
                if (c != 0) return c;
                StatEvent ea = byId.get(a), eb = byId.get(b);
                c = nz(ea.title).compareToIgnoreCase(
                        nz(eb.title));
                return c != 0 ? c : nz(ea.artist)
                        .compareToIgnoreCase(nz(eb.artist));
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
                TextView pill = Ui.text(ctx,
                        fmtThousands(counts.get(key)[0]) + "\u00d7",
                        15, true, 0xFFBE185D);
                pill.setBackground(Ui.rounded(
                        p.dark ? 0xFF3A2432 : 0xFFFCE7F3, dp(host, 999)));
                pill.setPadding(dp(host, 12), dp(host, 5),
                        dp(host, 12), dp(host, 5));
                r.addView(pill);
                if (!nz(e.videoId).isEmpty()) {
                    InnerTube.Song song = new InnerTube.Song();
                    song.videoId = e.videoId;
                    song.title = e.title;
                    song.artist = e.artist;
                    song.thumbnail = e.thumbnail;
                    Ui.a11y(r, e.title + ", " + e.artist + ", "
                            + fmtThousands(counts.get(key)[0])
                            + " kali diputar. Ketuk untuk "
                            + "memutar", null);
                    Ui.ripple(r, 14, host.dark());
                    r.setOnClickListener(v -> host.playSongs(
                            Collections.singletonList(song), 0));
                }
                wrap.addView(r);
            }
            return wrap;
        }

        /** Artis paling sering: 3 teratas menurut jumlah
         *  putar (label jujur), waktu dengar penentu seri. */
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
                int c = Integer.compare(counts.get(b),
                        counts.get(a));
                if (c != 0) return c;
                c = Double.compare(secs.get(b), secs.get(a));
                return c != 0 ? c : a.compareToIgnoreCase(b);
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
                        firstGrapheme(artist),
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
                Ui.a11y(r, artist + ", "
                        + fmtThousands(counts.get(artist))
                        + " lagu diputar, "
                        + fmtJamMnt(secs.get(artist))
                        + ". Ketuk untuk membuka artis", null);
                Ui.ripple(r, 14, host.dark());
                r.setOnClickListener(v -> {
                    Api.Item item = new Api.Item();
                    item.kind = "artist";
                    item.title = artist;
                    host.openItem(item);
                });
                wrap.addView(r);
            }
            return wrap;
        }

        // ---- Riwayat ----------------------------------------------------

        private void openHistory() {
            LinearLayout content = overlay.show();
            View header = subPageHeader(host, "Riwayat", 32,
                    v -> overlay.hide(), null, false);
            content.addView(header);
            Ui.stickyHeaderButtons(header);
            final List<InnerTube.Song> songs = parseSongs(
                    NativeData.historyJson(host.ctx()));
            if (songs.isEmpty()) {
                content.addView(Ui.empty(host,
                        "Belum ada lagu yang diputar.", null));
                return;
            }
            content.addView(mutedBlock(host,
                    "100 lagu terakhir, tanpa duplikat. Ketuk "
                            + "lagu memutar riwayat dari lagu itu."));
            TextView clearHistory = Ui.text(host.ctx(),
                    "Hapus riwayat", 15, true, Ui.ACCENT);
            clearHistory.setGravity(Gravity.CENTER);
            clearHistory.setMinHeight(dp(host, 48));
            clearHistory.setPadding(dp(host, 18), dp(host, 10),
                    dp(host, 18), dp(host, 10));
            Ui.ripple(clearHistory, 12, host.dark());
            Ui.a11y(clearHistory, "Hapus riwayat", null);
            clearHistory.setOnClickListener(v ->
                    confirmClearLocal("Hapus riwayat?",
                            "Daftar lagu yang baru diputar "
                                    + "dihapus dari perangkat ini. "
                                    + "Statistik dengar tidak ikut "
                                    + "terhapus.",
                            () -> {
                                NativeData.setRaw(host.ctx(),
                                        NativeData.KEY_HISTORY,
                                        "[]");
                                host.toast("Riwayat dihapus");
                                overlay.hide();
                            }));
            content.addView(clearHistory);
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
                    item.artistId = j.optString("artistId");
                    item.albumId = j.optString("albumId");
                    item.artist = InnerTube.cleanArtistText(
                            j.optString("artist"), item.artistId);
                    item.album = InnerTube.cleanAlbumText(
                            j.optString("album"), item.albumId);
                    item.thumbnail = j.optString("thumbnail");
                    item.browseId = j.optString("browseId");
                    item.videoId = j.optString("videoId");
                    item.durationSec = j.optInt("durationSec", 0);
                    item.params = j.optString("params");
                    item.pageType = j.optString("pageType");
                    item.playlistId = j.optString("playlistId");
                    item.musicVideoType =
                            j.optString("musicVideoType");
                    item.query = j.optString("query");
                    item.tileKey = j.optString("tileKey");
                    item.rank = j.optString("rank");
                    item.trend = j.optString("trend");
                    item.setVideoId = j.optString("setVideoId");
                    item.displayArtist =
                            InnerTube.cleanDisplayArtistText(
                                    j.optString("displayArtist"),
                                    item.artistId);
                    if (!"artist".equals(item.kind)) {
                        item.subtitle =
                                InnerTube
                                        .cleanDisplayArtistText(
                                                item.subtitle, "");
                    }
                    item.explicit = j.optBoolean("explicit");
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

    private static String recentKey(Api.Item item) {
        if (item == null) return "";
        return nz(item.kind) + "|"
                + (!nz(item.videoId).isEmpty() ? item.videoId
                        : !nz(item.browseId).isEmpty()
                                ? item.browseId + "|" + nz(item.params)
                                : !nz(item.playlistId).isEmpty()
                                        ? item.playlistId
                                        : nz(item.title));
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
            String cleanArtist = InnerTube.cleanArtistText(
                    nz(item.artist), nz(item.artistId));
            String cleanSubtitle = "artist".equals(item.kind)
                    ? nz(item.subtitle)
                    : InnerTube.cleanDisplayArtistText(
                            nz(item.subtitle), "");
            entry.put("subtitle", !cleanSubtitle.isEmpty()
                    ? cleanSubtitle : cleanArtist);
            entry.put("artist", cleanArtist);
            entry.put("thumbnail", nz(item.thumbnail));
            entry.put("browseId", nz(item.browseId));
            entry.put("videoId", nz(item.videoId));
            entry.put("artistId", nz(item.artistId));
            entry.put("album", InnerTube.cleanAlbumText(
                    nz(item.album), nz(item.albumId)));
            entry.put("albumId", nz(item.albumId));
            entry.put("durationSec", item.durationSec);
            entry.put("params", nz(item.params));
            entry.put("pageType", nz(item.pageType));
            entry.put("playlistId", nz(item.playlistId));
            entry.put("musicVideoType", nz(item.musicVideoType));
            entry.put("query", nz(item.query));
            entry.put("tileKey", nz(item.tileKey));
            entry.put("rank", nz(item.rank));
            entry.put("trend", nz(item.trend));
            entry.put("setVideoId", nz(item.setVideoId));
            entry.put("displayArtist",
                    InnerTube.cleanDisplayArtistText(
                            nz(item.displayArtist),
                            nz(item.artistId)));
            entry.put("explicit", item.explicit);
            String key = recentKey(item);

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
                    k = "query|" + o;
                } else if (o instanceof JSONObject) {
                    JSONObject j = (JSONObject) o;
                    Api.Item old = new Api.Item();
                    old.kind = j.optString("kind", "song");
                    old.videoId = j.optString("videoId");
                    old.browseId = j.optString("browseId");
                    old.params = j.optString("params");
                    old.playlistId = j.optString("playlistId");
                    old.title = j.optString("title");
                    k = recentKey(old);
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
        private boolean inAllResults = false;
        private boolean allResultsClosing = false;
        private ScrollView searchScroll;
        private View avatarSlot;
        private LinearLayout topRow;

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

            ScrollView scroll = new Ui.StickyScrollView(ctx);
            searchScroll = scroll;
            scroll.setVerticalScrollBarEnabled(false);
            LinearLayout content = col(ctx);
            content.setPadding(0, 0, 0, bottomPad(host));
            scroll.addView(content);
            root.addView(scroll, Ui.matchParent());

            // Search pill + avatar (JS .search-top / .search-box).
            LinearLayout top = row(ctx);
            topRow = top;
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
            input.setHint("Artis, lagu, album, dan lainnya");
            input.setContentDescription("Cari artis, lagu, "
                    + "album, dan lainnya");
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                input.setImportantForAutofill(
                        View.IMPORTANT_FOR_AUTOFILL_NO);
            }
            input.setHintTextColor(p.muted);
            input.setTextColor(p.text);
            input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
            input.setTypeface(Ui.font(ctx, 400));
            input.setSingleLine(true);
            input.setBackground(null);
            input.setPadding(dp(host, 9), dp(host, 7), dp(host, 4), dp(host, 7));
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
            Ui.ripple(clear, 999, host.dark());
            Ui.expandTouch(clear);
            clear.setOnClickListener(v -> {
                suppressWatcher = true;
                input.setText("");
                suppressWatcher = false;
                query = "";
                clearBtn.setVisibility(View.GONE);
                if (pendingSearch != null) {
                    input.removeCallbacks(pendingSearch);
                    pendingSearch = null;
                }
                seq++; // cancel any in-flight render
                allSeq++;
                inAllResults = false;
                lastSections = null;
                renderRecent();
            });
            clearBtn = clear;
            pill.addView(clear, lp(dp(host, 32), dp(host, 36)));

            top.addView(pill, weightLp());
            View spacer = new View(ctx);
            top.addView(spacer, lp(dp(host, 12), 1));
            avatarSlot = avatarView(host, Ui.TAB_HEADER_CIRCLE_DP);
            top.addView(avatarSlot);
            content.addView(top);
            Ui.stickyHeaderButtons(top);

            // Isi Cari memudar sebelum header menetap
            // (mock wavebeat-cari-scroll-header.gif):
            // gradasi latar halaman di atas isi results
            // saja, pill cari + avatar di luar kolom ini
            // tetap pekat dan menetap.
            results = new Ui.TopFadeColumn(ctx, p.bg);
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
                    if (q.isEmpty()) {
                        seq++;
                        allSeq++;
                        inAllResults = false;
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
                // Aksi keyboard membatalkan debounce: pencarian
                // yang sama tidak jalan dua kali.
                if (pendingSearch != null) {
                    input.removeCallbacks(pendingSearch);
                    pendingSearch = null;
                }
                if (!q.isEmpty()) doSearch(q);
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
                    && !query.trim().isEmpty()) {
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
            if (!q.isEmpty()) {
                if (force) Api.invalidatePageCache("search|");
                inAllResults = false;
                doSearch(q);
            } else renderRecent();
        }

        /** Isi Cari dibangun ulang (ketik/segarkan/ganti
         *  akun): luncuran halaman dibatalkan, isi baru
         *  tampil di tempatnya tanpa sisa geseran. */
        private void resetResultsAnim() {
            allResultsClosing = false;
            if (results == null) return;
            results.animate().cancel();
            results.setTranslationX(0f);
            results.setAlpha(1f);
        }

        @Override public boolean handleBack() {
            if (allResultsClosing) return true;
            if (inAllResults) {
                inAllResults = false;
                final int mySeq = ++allSeq;
                allResultsClosing = true;
                // Kembali seperti subhalaman Pengaturan
                // (Beta v1.29.32): semua hasil meluncur
                // keluar ke kanan, hasil pencarian kembali
                // dari geseran 25% + redup. Pill cari tetap.
                Ui.disableTouchRecursive(results);
                Ui.pageExit(host.ctx(), results, null, () -> {
                    allResultsClosing = false;
                    if (mySeq != allSeq) return;
                    renderSections(lastSections, lastQuery);
                    if (searchScroll != null) {
                        searchScroll.scrollTo(0, 0);
                    }
                    Ui.pageReturn(host.ctx(), results, null);
                });
                return true;
            }
            return false;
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
                inAllResults = false;
                seq++;
                allSeq++;
                Api.invalidatePageCache("search|");
                if (query.trim().isEmpty()) renderRecent();
            }
            if (builtDark != host.dark()) {
                build(); // preserves query + results
                return;
            }
            if (!builtPhoto.equals(nz(host.accountPhoto()))) {
                // Foto saja: ganti avatar, query/hasil/fokus/
                // scroll tetap.
                builtPhoto = nz(host.accountPhoto());
                if (topRow != null && avatarSlot != null) {
                    int idx = topRow.indexOfChild(avatarSlot);
                    if (idx >= 0) {
                        avatarSlot = avatarView(host, Ui.TAB_HEADER_CIRCLE_DP);
                        topRow.removeViewAt(idx);
                        topRow.addView(avatarSlot, idx);
                    }
                }
            }
            if (!showingResults && !inAllResults) renderRecent();
        }

        // ---- recent searches -------------------------------------------

        private void renderRecent() {
            showingResults = false;
            if (results == null) return;
            resetResultsAnim();
            Context ctx = host.ctx();
            Ui.P p = Ui.palette(host.dark());
            results.removeAllViews();
            final List<RecentEntry> entries = parseRecents(ctx);
            if (entries.isEmpty()) {
                TextView empty = Ui.text(ctx,
                        "Cari artis, lagu, atau album favoritmu.",
                        15, false, p.muted);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(host, 24), dp(host, 48),
                        dp(host, 24), dp(host, 48));
                results.addView(empty);
                return;
            }
            LinearLayout head = row(ctx);
            head.setPadding(dp(host, 20), dp(host, 20), dp(host, 20), dp(host, 6));
            TextView recentTitle = Ui.oneLine(Ui.text(ctx,
                    "Terbaru dibuka", 24, true, p.text));
            heading(recentTitle);
            head.addView(recentTitle, weightLp());
            TextView clearAll = Ui.text(ctx, "Hapus", 16, false, p.text);
            clearAll.setPadding(dp(host, 12), dp(host, 4), 0, dp(host, 4));
            clearAll.setGravity(Gravity.CENTER_VERTICAL);
            Ui.a11y(clearAll, "Hapus terbaru dibuka", null);
            Ui.ripple(clearAll, 999, host.dark());
            Ui.expandTouch(clearAll);
            clearAll.setOnClickListener(v -> {
                // Hapus semua butuh konfirmasi.
                LinearLayout panel = SongMenu.newPanel(ctx, p);
                TextView headTv = Ui.text(ctx,
                        "Hapus terbaru dibuka?", 17, true, p.text);
                headTv.setGravity(Gravity.CENTER);
                headTv.setPadding(dp(host, 16), dp(host, 14),
                        dp(host, 16), dp(host, 10));
                panel.addView(headTv);
                panel.addView(SongMenu.menuRow(host,
                        Ui.IconView.TRASH, "Hapus semua", false,
                        () -> {
                            NativeData.setRaw(ctx,
                                    NativeData.KEY_RECENT_SEARCHES,
                                    "[]");
                            renderRecent();
                            host.toast("Terbaru dibuka dihapus");
                        }));
                panel.addView(SongMenu.divider(ctx, p));
                panel.addView(SongMenu.menuRow(host,
                        Ui.IconView.X, "Batal", false, () -> {}));
                SongMenu.showSheet(host, panel, true);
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
                    + " dari terbaru dibuka", null);
            Ui.ripple(xBtn, 999, host.dark());
            Ui.expandTouch(xBtn);
            xBtn.setOnClickListener(v -> {
                removeRecent(entry);
                renderRecent();
            });
            rowView.addView(xBtn, lp(dp(host, 36), dp(host, 44)));

            Ui.a11y(rowView, nz(item.title) + ", " + sub, null);
            Ui.ripple(rowView, 14, host.dark());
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

        /** Hapus berdasarkan identitas entri, bukan indeks
         *  array mentah yang bisa bergeser. */
        private void removeRecent(RecentEntry entry) {
            Context ctx = host.ctx();
            String key = entry.query
                    ? "query|" + nz(entry.item.title)
                    : recentKey(entry.item);
            try {
                JSONArray cur = new JSONArray(
                        NativeData.recentSearchesJson(ctx));
                JSONArray out = new JSONArray();
                boolean removed = false;
                for (int i = 0; i < cur.length(); i++) {
                    Object o = cur.opt(i);
                    String k;
                    if (o instanceof String) {
                        k = "query|" + o;
                    } else if (o instanceof JSONObject) {
                        JSONObject j = (JSONObject) o;
                        Api.Item old = new Api.Item();
                        old.kind = j.optString("kind", "song");
                        old.videoId = j.optString("videoId");
                        old.browseId = j.optString("browseId");
                        old.params = j.optString("params");
                        old.playlistId = j.optString("playlistId");
                        old.title = j.optString("title");
                        k = recentKey(old);
                    } else {
                        continue;
                    }
                    if (!removed && k.equals(key)) {
                        removed = true;
                        continue;
                    }
                    out.put(o);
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
            if (q == null || q.trim().isEmpty()) {
                renderRecent();
                return;
            }
            resetResultsAnim();
            allSeq++; // pencarian baru membatalkan akhir
            // luncuran keluar semua hasil yang sedang jalan
            if (AudioFx.isOfflineMode(host.ctx())) {
                showingResults = true;
                inAllResults = false;
                seq++;
                results.removeAllViews();
                results.addView(Ui.empty(host,
                        "Mode offline aktif. Pencarian butuh "
                                + "internet; lagu unduhan ada di "
                                + "Perpus dan Pengaturan.",
                        null));
                return;
            }
            showingResults = true;
            inAllResults = false;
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
                            // Kosong sah bukan gagal: hanya
                            // bendera Api yang menandai belum
                            // lengkap.
                            searchIncomplete = result.incomplete
                                    || result.failed
                                    || sections == null;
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
                        // Hasil progresif tidak menimpa halaman
                        // Lihat Semua yang sedang dibuka/ditutup.
                        if (!inAllResults && !allResultsClosing) {
                            renderSections(sections, q);
                        }
                    })));
        }

        private void renderSections(List<Api.Section> sections, String q) {
            showingResults = true;
            if (results == null) return;
            resetResultsAnim();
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
                        copy.incomplete = s.incomplete;
                        copy.contentIncomplete =
                                s.contentIncomplete;
                        copy.failed = s.failed;
                        copy.authExpired = s.authExpired;
                        copy.errorKind = nz(s.errorKind);
                        copy.droppedCount = s.droppedCount;
                        copy.pendingSwapCount =
                                s.pendingSwapCount;
                        copy.shelfKind = nz(s.shelfKind);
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
                        searchIncomplete ? () -> {
                            Api.invalidatePageCache("search|");
                            doSearch(q);
                        } : null));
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
            List<Api.Item> items = section.items;
            boolean songSection = title.equalsIgnoreCase("Lagu")
                    || title.equalsIgnoreCase("Episode")
                    || allSongs(items);
            int shownLimit = songSection ? 5 : 4;
            boolean hasMore = items.size() > shownLimit
                    || !nz(section.moreBrowseId).isEmpty()
                    || Ui.incompleteFlag(section);
            wrap.addView(searchSectionHead(title,
                    hasMore
                            ? () -> openAllResults(section, q)
                            : null));
            boolean artistSection = title.equalsIgnoreCase("Artis");
            if (songSection) {
                List<Api.Item> shown = songItemsOf(items);
                int limit = Math.min(5, shown.size());
                for (int i = 0; i < limit; i++) {
                    final Api.Item item = shown.get(i);
                    View rowView = Ui.songRow(host, item, shown, true);
                    rowView.setOnClickListener(v -> {
                        addRecentSearch(ctx, item);
                        if (Ui.isSongItem(item)) {
                            host.playItem(item, shown);
                        } else {
                            host.openItem(item);
                        }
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
            heading(t);
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setIncludeFontPadding(false);
            head.addView(t, new LinearLayout.LayoutParams(0,
                    dp(host, 34), 1f));
            if (click != null) {
                View chevron = Ui.sectionChevron(host, click);
                chevron.setContentDescription(
                        "Lihat Semua " + title);
                head.addView(chevron);
            }
            return head;
        }

        /** Grid kartu: 2 kolom HP (maks 4 = 2x2 di depan),
         *  kolom bertambah di layar lebar. */
        private View cardGrid2x2(List<Api.Item> items, boolean round,
                                 int limit) {
            Context ctx = host.ctx();
            LinearLayout wrap = col(ctx);
            int screenWDp = Math.round(ctx.getResources()
                    .getDisplayMetrics().widthPixels
                    / ctx.getResources().getDisplayMetrics().density);
            int cols = screenWDp >= 840 ? 4
                    : screenWDp >= 600 ? 3 : 2;
            int cardWDp = (Math.min(screenWDp, 1080) - 40
                    - 14 * (cols - 1)) / cols;
            int shown = Math.min(limit, items.size());
            for (int i = 0; i < shown; i += cols) {
                LinearLayout rowView = row(ctx);
                rowView.setGravity(Gravity.TOP);
                rowView.setPadding(dp(host, 20), 0, dp(host, 20), 0);
                LinearLayout.LayoutParams rowLp = lp(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rowLp.topMargin = dp(host, 18);
                rowView.setLayoutParams(rowLp);
                for (int c = 0; c < cols && i + c < shown; c++) {
                    final Api.Item item = items.get(i + c);
                    View card = Ui.itemCard(host, item, round, cardWDp);
                    card.setOnClickListener(v -> {
                        addRecentSearch(ctx, item);
                        if (Ui.isSongItem(item)) {
                            host.playItem(item, items);
                        } else {
                            host.openItem(item);
                        }
                    });
                    if (Ui.isSongItem(item)) {
                        longPressA11y(card, "Menu lagu",
                                () -> host.songMenuLong(
                                        item.toSong()));
                        card.setOnLongClickListener(v -> {
                            host.songMenuLong(item.toSong());
                            return true;
                        });
                    }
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
            boolean wasInAll = inAllResults;
            inAllResults = true;
            if (searchScroll != null) searchScroll.scrollTo(0, 0);
            results.removeAllViews();
            LinearLayout head = row(ctx);
            head.setPadding(dp(host, 20), dp(host, 14),
                    dp(host, 20), dp(host, 10));
            View allBack = Ui.topGlassCircle(host,
                    Ui.IconView.CHEVRON_LEFT,
                    v -> handleBack(), Ui.TAB_HEADER_CIRCLE_DP);
            Ui.a11y(allBack, "Kembali ke hasil pencarian", null);
            head.addView(allBack);
            TextView t = Ui.oneLine(Ui.text(ctx, title, 28, true, p.text));
            t.setTag(Ui.STICKY_SCROLL_AWAY_TAG);
            LinearLayout.LayoutParams tlp = weightLp();
            tlp.leftMargin = dp(host, 14);
            head.addView(t, tlp);
            results.addView(head);
            Ui.stickyHeaderButtons(head);
            LinearLayout body = col(ctx);
            results.addView(body);
            renderAllBody(body, section.items, songSection,
                    artistSection);
            if (wasInAll) {
                // Coba lagi di halaman yang sama: tanpa
                // animasi masuk lagi.
                resetResultsAnim();
            } else {
                // Masuk seperti subhalaman Pengaturan
                // (Beta v1.29.32); pill cari tetap diam.
                Ui.pageEnter(ctx, results, null, null);
            }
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
                    if (incompleteAll) {
                        // Continuation selesai tanpa hasil
                        // lanjutan bukan kegagalan; hanya
                        // kegagalan sungguhan diberi banner.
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
