package com.denny.music;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pop up lagu (titik tiga): bottom sheet seperti #sheet-menu di
 * index.html — kepala cover+judul+artis, lalu Putar berikutnya,
 * Tambah ke antrean, Favorit, Tambah ke playlist, Bagikan,
 * Lihat Artis, Lihat Album. Tema terang/gelap mengikuti Host.
 * Helper sheet-nya dipakai juga DetailActivity (urutkan/akun).
 */
public final class SongMenu {

    private SongMenu() {}

    /**
     * v1.6.6 (Denny): popup di luar pemutar TANPA header.
     * Titik tiga: keluar dari bawah naik mulus. Tahan lama:
     * melayang di tengah, membesar halus, latar blur.
     */
    public static void show(final Host host, final InnerTube.Song song,
                            boolean center) {
        if (host == null || song == null) return;
        final Context ctx = host.ctx();
        if (ctx == null) return;
        try {
            Ui.P p = Ui.palette(host.dark());
            LinearLayout panel = newPanel(ctx, p);

            boolean fav = NativeData.isFavorite(ctx, song.videoId);
            // Urutan Denny di semua popup lagu: Putar,
            // Putar berikutnya, Tambah ke antrean.
            panel.addView(menuRow(host, Ui.IconView.PLAY, "Putar",
                    false, () -> host.playSongs(
                            Collections.singletonList(song), 0)));
            panel.addView(divider(ctx, p));
            panel.addView(menuRow(host, Ui.IconView.NEXT, "Putar berikutnya",
                    false, () -> playNext(host, song)));
            panel.addView(divider(ctx, p));
            panel.addView(menuRow(host, Ui.IconView.LIST, "Tambah ke antrean",
                    false, () -> append(host, song)));
            panel.addView(divider(ctx, p));
            panel.addView(menuRow(host, Ui.IconView.STAR,
                    fav ? "Hapus dari Favorit" : "Tambah ke Favorit", fav,
                    () -> {
                        NativeData.setFavorite(ctx,
                                song.toJson().toString(), !fav);
                        host.toast(!fav ? "Ditambah ke favorit"
                                : "Dihapus dari favorit");
                    }));
            panel.addView(divider(ctx, p));
            panel.addView(menuRow(host, Ui.IconView.PLUS, "Tambah ke playlist",
                    false, () -> showPlaylists(host, song, center)));
            // v1.7.5 (Denny): unduh lagu buat offline.
            panel.addView(divider(ctx, p));
            boolean downloaded = Downloads.isDownloaded(ctx, song.videoId);
            panel.addView(menuRow(host, Ui.IconView.DOWNLOAD,
                    downloaded ? "Hapus unduhan"
                            : Downloads.isDownloading(song.videoId)
                                    ? "Sedang diunduh…"
                                    : "Unduh untuk offline",
                    downloaded, () -> {
                        if (Downloads.isDownloaded(ctx, song.videoId)) {
                            Downloads.delete(ctx, song.videoId);
                            host.toast("Unduhan dihapus");
                        } else {
                            host.toast("Mengunduh "
                                    + nz(song.title) + "…");
                            Downloads.download(ctx, song,
                                    (ok, msg) -> host.toast(msg));
                        }
                    }));
            panel.addView(divider(ctx, p));
            panel.addView(menuRow(host, Ui.IconView.SHARE, "Bagikan",
                    false, () -> share(host, song)));
            if (!nz(song.artist).isEmpty() || !nz(song.artistId).isEmpty()) {
                panel.addView(divider(ctx, p));
                panel.addView(menuRow(host, Ui.IconView.PERSON, "Lihat Artis",
                        false, () -> openArtist(host, song)));
            }
            panel.addView(divider(ctx, p));
            panel.addView(menuRow(host, Ui.IconView.DISC, "Lihat Album",
                    false, () -> openAlbum(host, song)));

            showSheet(host, panel, center);
        } catch (Throwable t) {
            host.toast("Menu lagu tidak tersedia");
        }
    }

    // ---- actions -----------------------------------------------------------

    private static void playNext(Host host, InnerTube.Song song) {
        if (queueActive()) {
            if (sendQueueAction(host, PlayerService.ACTION_PLAY_NEXT, song)) {
                host.toast("Diputar berikutnya");
                return;
            }
        }
        host.playSongs(Collections.singletonList(song), 0);
    }

    private static void append(Host host, InnerTube.Song song) {
        if (queueActive()) {
            if (sendQueueAction(host, PlayerService.ACTION_APPEND, song)) {
                host.toast("Ditambah ke antrean");
                return;
            }
        }
        host.playSongs(Collections.singletonList(song), 0);
    }

    private static boolean queueActive() {
        try {
            return PlayerService.instance != null
                    && PlayerService.currentSong() != null
                    && !PlayerService.queue.isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean sendQueueAction(Host host, String action,
                                           InnerTube.Song song) {
        try {
            JSONArray q = new JSONArray();
            q.put(song.toJson());
            Intent i = new Intent(host.ctx(), PlayerService.class)
                    .setAction(action)
                    .putExtra("queue", q.toString());
            host.ctx().startService(i);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void share(Host host, InnerTube.Song song) {
        try {
            String text = nz(song.title)
                    + (nz(song.artist).isEmpty() ? "" : " — " + song.artist)
                    + "\nhttps://music.youtube.com/watch?v=" + nz(song.videoId);
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, text);
            Intent chooser = Intent.createChooser(send, "Bagikan");
            if (!(host.ctx() instanceof android.app.Activity)) {
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            host.ctx().startActivity(chooser);
        } catch (Throwable t) {
            host.toast("Bagikan tidak tersedia");
        }
    }

    /** ID artis YTM = channel UC...; ID album = MPREb...
     *  ID yang tertukar jenisnya jangan dibuka apa adanya
     *  (halaman salah/kosong) -- cari ulang lewat nama. */
    static boolean artistIdSane(String id) {
        return id != null && id.startsWith("UC") && id.length() > 10;
    }

    static boolean albumIdSane(String id) {
        return id != null && (id.startsWith("MPRE") || id.startsWith("OLAK"))
                && id.length() > 8;
    }

    private static InnerTube.Song copyWithoutBadIds(InnerTube.Song s) {
        InnerTube.Song c = InnerTube.Song.fromJson(s.toJson());
        if (!artistIdSane(c.artistId)) c.artistId = "";
        if (!albumIdSane(c.albumId)) c.albumId = "";
        return c;
    }

    private static void openArtist(final Host host, final InnerTube.Song song) {
        if (artistIdSane(song.artistId)) {
            Api.Item item = new Api.Item();
            item.kind = "artist";
            item.browseId = song.artistId;
            item.title = nz(song.artist);
            host.openItem(item);
            return;
        }
        host.toast("Mencari artis…");
        Ui.io(() -> {
            Api.Item found = null;
            try { found = Api.resolveArtist(copyWithoutBadIds(song)); } catch (Throwable ignored) {}
            final Api.Item result = found;
            Ui.main(() -> {
                if (result != null) host.openItem(result);
                else host.toast("Halaman artis tidak ditemukan");
            });
        });
    }

    private static void openAlbum(final Host host, final InnerTube.Song song) {
        if (albumIdSane(song.albumId)) {
            Api.Item item = new Api.Item();
            item.kind = "album";
            item.browseId = song.albumId;
            item.title = nz(song.album);
            item.artist = nz(song.artist);
            item.artistId = nz(song.artistId);
            item.thumbnail = nz(song.thumbnail);
            host.openItem(item);
            return;
        }
        host.toast("Mencari album…");
        Ui.io(() -> {
            Api.Item found = null;
            try { found = Api.resolveAlbum(copyWithoutBadIds(song)); } catch (Throwable ignored) {}
            final Api.Item result = found;
            Ui.main(() -> {
                if (result != null) host.openItem(result);
                else host.toast("Halaman album tidak ditemukan");
            });
        });
    }

    /**
     * Mulai radio dari lagu ini (popup pemutar + handBack
     * MainActivity). Lagu yang sedang bunyi tidak di-restart:
     * antrean sesudahnya diganti lagu radio terkait. Bila lagu
     * ini bukan yang sedang diputar, antrean radio diputar
     * mulai dari lagu ini. Mode offline: radio butuh jaringan,
     * ditolak dengan pesan (unduhan tetap bisa diputar).
     */
    public static void startRadio(final Host host,
                                  final InnerTube.Song song) {
        if (host == null || song == null
                || nz(song.videoId).isEmpty()) return;
        if (AudioFx.isOfflineMode(host.ctx())) {
            host.toast("Mode offline aktif: radio tidak tersedia, "
                    + "putar lagu unduhan");
            return;
        }
        host.toast("Memulai radio\u2026");
        Ui.io(() -> {
            List<InnerTube.Song> radio = new ArrayList<>();
            try {
                List<InnerTube.Song> got =
                        InnerTube.radioQueue(song.videoId);
                if (got != null) radio = got;
            } catch (Throwable ignored) {}
            final List<InnerTube.Song> result = radio;
            Ui.main(() -> {
                if (result.isEmpty()) {
                    host.toast("Radio tidak tersedia untuk lagu ini");
                    return;
                }
                InnerTube.Song cur = PlayerService.currentSong();
                if (cur != null && song.videoId.equals(cur.videoId)
                        && PlayerService.instance != null) {
                    synchronized (PlayerService.queue) {
                        int keep = Math.min(PlayerService.index + 1,
                                PlayerService.queue.size());
                        while (PlayerService.queue.size() > keep) {
                            PlayerService.queue.remove(
                                    PlayerService.queue.size() - 1);
                        }
                        java.util.Set<String> seen =
                                new java.util.HashSet<>();
                        for (InnerTube.Song q : PlayerService.queue) {
                            seen.add(q.videoId);
                        }
                        for (InnerTube.Song r : result) {
                            if (r != null && !nz(r.videoId).isEmpty()
                                    && seen.add(r.videoId)) {
                                PlayerService.queue.add(r);
                            }
                        }
                    }
                    PlayerService.notifyQueueChanged();
                    host.toast("Radio dimulai dari lagu ini");
                } else {
                    List<InnerTube.Song> queue = new ArrayList<>();
                    queue.add(song);
                    java.util.Set<String> seen =
                            new java.util.HashSet<>();
                    seen.add(song.videoId);
                    for (InnerTube.Song r : result) {
                        if (r != null && !nz(r.videoId).isEmpty()
                                && seen.add(r.videoId)) queue.add(r);
                    }
                    host.playSongs(queue, 0);
                    host.toast("Radio dimulai dari lagu ini");
                }
            });
        });
    }

    /** Sheet kedua: Favorit lokal + playlist akun. */
    public static void showPlaylists(final Host host,
                                      final InnerTube.Song song,
                                      boolean center) {
        final Context ctx = host.ctx();
        Ui.P p = Ui.palette(host.dark());
        LinearLayout panel = newPanel(ctx, p);

        TextView head = Ui.text(ctx, "Tambah ke playlist", 16, true, p.text);
        head.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 13),
                Ui.dp(ctx, 16), Ui.dp(ctx, 9));
        panel.addView(head);

        final boolean fav = NativeData.isFavorite(ctx, song.videoId);
        panel.addView(menuRow(host, Ui.IconView.STAR, "Favorit di HP Ini", fav,
                () -> {
                    if (fav) {
                        host.toast("Sudah ada di favorit");
                    } else {
                        NativeData.setFavorite(ctx,
                                song.toJson().toString(), true);
                        host.toast("Ditambah ke favorit");
                    }
                }));

        // Baris loading, diganti daftar playlist akun setelah fetch.
        final LinearLayout loadingRow = new LinearLayout(ctx);
        loadingRow.setOrientation(LinearLayout.HORIZONTAL);
        loadingRow.setGravity(Gravity.CENTER_VERTICAL);
        loadingRow.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 14),
                Ui.dp(ctx, 16), Ui.dp(ctx, 14));
        Ui.Spinner spinner = new Ui.Spinner(ctx, p.muted);
        loadingRow.addView(spinner,
                new LinearLayout.LayoutParams(Ui.dp(ctx, 20), Ui.dp(ctx, 20)));
        TextView loadingText = Ui.text(ctx, "Memuat playlist…", 15, false,
                p.muted);
        LinearLayout.LayoutParams ltLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ltLp.leftMargin = Ui.dp(ctx, 14);
        loadingRow.addView(loadingText, ltLp);
        panel.addView(divider(ctx, p));
        panel.addView(loadingRow);

        final Dialog dialog = showSheet(host, panel, center);
        if (dialog == null) return;

        if (AudioFx.isOfflineMode(ctx)) {
            // Mode offline: playlist akun butuh jaringan;
            // Favorit lokal di atas tetap bisa dipakai.
            panel.removeView(loadingRow);
            TextView offline = Ui.text(ctx,
                    "Mode offline aktif: playlist akun tidak "
                            + "dimuat.", 15, false, p.muted);
            offline.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 14),
                    Ui.dp(ctx, 16), Ui.dp(ctx, 14));
            panel.addView(offline);
            return;
        }

        Ui.io(() -> {
            List<Api.Item> playlists = new ArrayList<>();
            try {
                List<Api.Item> got = Api.accountPlaylists();
                if (got != null) playlists = got;
            } catch (Throwable ignored) {}
            final List<Api.Item> result = playlists;
            Ui.main(() -> {
                if (!dialog.isShowing()) return;
                panel.removeView(loadingRow);
                int shown = 0;
                for (final Api.Item pl : result) {
                    if (pl == null || shown >= 30) continue;
                    final String playlistId = playlistIdOf(pl);
                    if (playlistId.isEmpty()) continue;
                    shown++;
                    panel.addView(divider(ctx, p));
                    panel.addView(menuRow(host, Ui.IconView.PLUS,
                            nz(pl.title).isEmpty() ? "Playlist" : pl.title,
                            false, () -> addToPlaylist(host, song, pl,
                                    playlistId)));
                }
                if (shown == 0) {
                    TextView empty = Ui.text(ctx,
                            "Belum ada playlist di akunmu.", 15, false, p.muted);
                    empty.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 14),
                            Ui.dp(ctx, 16), Ui.dp(ctx, 14));
                    panel.addView(empty);
                }
            });
        });
    }

    private static String playlistIdOf(Api.Item pl) {
        String id = nz(pl.playlistId);
        if (id.isEmpty()) id = nz(pl.browseId);
        if (id.startsWith("VL")) id = id.substring(2);
        return id;
    }

    private static void addToPlaylist(final Host host,
                                      final InnerTube.Song song,
                                      final Api.Item pl,
                                      final String playlistId) {
        Ui.io(() -> {
            boolean ok = false;
            try { ok = Api.addToPlaylist(playlistId, song); }
            catch (Throwable ignored) {}
            final boolean result = ok;
            Ui.main(() -> host.toast(result
                    ? "Ditambah ke " + nz(pl.title)
                    : "Gagal menambah ke " + nz(pl.title)));
        });
    }

    // ---- sheet building (dipakai juga DetailActivity) ----------------------

    /**
     * v1.6.6 (Denny, contoh disetujui): semua popup agak
     * transparan frosted glass -- permukaan tembus sedikit,
     * tepi halus, sudut besar; blur latar di showPopup.
     */
    static GradientDrawable frostedBg(Context ctx, boolean dark) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(dark ? 0xD61C1C1E : 0xDBFFFFFF);
        bg.setCornerRadius(Ui.dp(ctx, 26));
        bg.setStroke(Math.max(1, Ui.dp(ctx, 1)),
                dark ? 0x2EFFFFFF : 0x1F000000);
        return bg;
    }

    static LinearLayout newPanel(Context ctx, Ui.P p) {
        LinearLayout panel = new LinearLayout(ctx);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(frostedBg(ctx, p.dark));
        panel.setPadding(Ui.dp(ctx, 8), Ui.dp(ctx, 8),
                Ui.dp(ctx, 8), Ui.dp(ctx, 8));
        panel.setElevation(Ui.dp(ctx, 18));
        return panel;
    }

    /** Ikon standar berwarna (bukan 3D), v1.6.6. */
    static int iconColor(int iconType) {
        switch (iconType) {
            case Ui.IconView.PLAY: return 0xFFFF453A;
            case Ui.IconView.NEXT: return 0xFF0A84FF;
            case Ui.IconView.LIST: return 0xFFBF5AF2;
            case Ui.IconView.STAR: return 0xFFFF9F0A;
            case Ui.IconView.PLUS: return 0xFF30D158;
            case Ui.IconView.SHARE: return 0xFF64D2FF;
            case Ui.IconView.PERSON: return 0xFFFF375F;
            case Ui.IconView.DISC: return 0xFFFF6482;
            case Ui.IconView.SORT: return 0xFF5E5CE6;
            case Ui.IconView.RADIO: return 0xFFFF453A;
            case Ui.IconView.HEART: return 0xFFFF375F;
            case Ui.IconView.TRASH: return 0xFFFF453A;
            case Ui.IconView.CHECK: return 0xFF30D158;
            case Ui.IconView.DOWNLOAD: return 0xFF0A84FF;
            default: return Ui.ACCENT;
        }
    }

    static View headView(Context ctx, Ui.P p, InnerTube.Song song) {
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 14),
                Ui.dp(ctx, 16), Ui.dp(ctx, 13));
        Ui.RoundImage cover = new Ui.RoundImage(ctx, 9);
        cover.setBackgroundColor(p.surface2);
        Img.load(cover, nz(song.thumbnail), 160);
        head.addView(cover,
                new LinearLayout.LayoutParams(Ui.dp(ctx, 52), Ui.dp(ctx, 52)));
        LinearLayout meta = new LinearLayout(ctx);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.leftMargin = Ui.dp(ctx, 13);
        meta.addView(Ui.oneLine(Ui.text(ctx, nz(song.title), 16.5f, true,
                p.text)));
        String sub = nz(song.artist);
        if (sub.isEmpty()) sub = nz(song.album);
        TextView subTv = Ui.oneLine(Ui.text(ctx, sub, 13.5f, false, p.muted));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Ui.dp(ctx, 2);
        meta.addView(subTv, subLp);
        head.addView(meta, metaLp);
        return head;
    }

    static View divider(Context ctx, Ui.P p) {
        View v = new View(ctx);
        v.setBackgroundColor(p.line);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.dp(ctx, 1))));
        return v;
    }

    /**
     * Baris menu sheet: ikon + label + centang aksen bila check.
     * Klik menutup sheet dulu (seperti closeMenu() di JS), lalu aksi.
     * Dialog ditutup lewat tag pada panel induk saat showSheet.
     */
    static View menuRow(final Host host, int iconType, String label,
                        boolean check, final Runnable action) {
        Context ctx = host.ctx();
        Ui.P p = Ui.palette(host.dark());
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 14),
                Ui.dp(ctx, 16), Ui.dp(ctx, 14));
        Ui.IconView icon = new Ui.IconView(ctx, iconType);
        icon.setIconColor(iconColor(iconType));
        icon.setStrokeUnits(1.8f);
        if (iconType == Ui.IconView.STAR) icon.setFilled(check);
        row.addView(icon,
                new LinearLayout.LayoutParams(Ui.dp(ctx, 22), Ui.dp(ctx, 22)));
        TextView tv = Ui.oneLine(Ui.text(ctx, label, 16.5f, false, p.text));
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tvLp.leftMargin = Ui.dp(ctx, 14);
        row.addView(tv, tvLp);
        if (check) {
            Ui.IconView mark = new Ui.IconView(ctx, Ui.IconView.CHECK);
            mark.setIconColor(Ui.ACCENT);
            mark.setStrokeUnits(2.4f);
            row.addView(mark, new LinearLayout.LayoutParams(
                    Ui.dp(ctx, 20), Ui.dp(ctx, 20)));
        }
        row.setOnClickListener(v -> {
            dismissSheetOf(v);
            if (action != null) {
                try { action.run(); } catch (Throwable ignored) {}
            }
        });
        return row;
    }

    /** ScrollView dengan tinggi maksimum (panel panjang tetap muat). */
    static class MaxScroll extends ScrollView {
        private final int maxH;

        MaxScroll(Context ctx, int maxH) {
            super(ctx);
            this.maxH = maxH;
            setVerticalScrollBarEnabled(false);
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int capped = MeasureSpec.makeMeasureSpec(maxH,
                    MeasureSpec.AT_MOST);
            super.onMeasure(wSpec, capped);
        }
    }

    /**
     * Tampilkan panel popup. center=false: keluar dari bawah
     * naik mulus (titik tiga). center=true: melayang di
     * tengah, muncul membesar halus + latar blur (tahan lama,
     * popup pemutar & sumber lirik). Mengembalikan Dialog.
     */
    static Dialog showSheet(final Host host, final LinearLayout panel,
                            boolean center) {
        return showPopup(host.ctx(), host.insetBottom(), panel, center);
    }

    public static Dialog showPopup(final Context ctx, int insetBottom,
                                   final LinearLayout panel,
                                   boolean center) {
        try {
            final Dialog dialog = new Dialog(ctx,
                    android.R.style.Theme_Translucent_NoTitleBar);
            int screenH = ctx.getResources().getDisplayMetrics().heightPixels;
            MaxScroll scroll = new MaxScroll(ctx, (int) (screenH * 0.82f));
            scroll.addView(panel, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            panel.setTag(dialog);

            FrameLayout wrap = new FrameLayout(ctx);
            FrameLayout.LayoutParams wrapLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (center) {
                wrapLp.gravity = Gravity.CENTER;
                wrapLp.leftMargin = Ui.dp(ctx, 22);
                wrapLp.rightMargin = Ui.dp(ctx, 22);
            } else {
                wrapLp.gravity = Gravity.BOTTOM;
                wrapLp.leftMargin = Ui.dp(ctx, 12);
                wrapLp.rightMargin = Ui.dp(ctx, 12);
                wrapLp.bottomMargin = insetBottom + Ui.dp(ctx, 12);
            }
            wrap.addView(scroll, wrapLp);
            wrap.setOnClickListener(v -> dialog.dismiss());
            scroll.setOnClickListener(v -> { /* telan klik panel */ });

            dialog.setContentView(wrap, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            Window w = dialog.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT);
                // Dim sama di semua popup (Denny, 2026-12-28:
                // latar semua popup disamakan seperti popup
                // Kualitas audio) -- tengah maupun bawah.
                w.setDimAmount(0.34f);
                w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                if (Build.VERSION.SDK_INT >= 31) {
                    // Latar blur di belakang popup frosted.
                    w.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                    w.getAttributes().setBlurBehindRadius(Ui.dp(ctx, 28));
                }
                w.setStatusBarColor(Color.TRANSPARENT);
                w.setNavigationBarColor(Color.TRANSPARENT);
                Ui.applySystemBars(w,
                        "dark".equals(NativeData.theme(ctx)));
                w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
                if (Build.VERSION.SDK_INT >= 30) {
                    w.setDecorFitsSystemWindows(false);
                }
            }
            dialog.show();
            if (center) {
                scroll.setAlpha(0f);
                scroll.setScaleX(0.92f);
                scroll.setScaleY(0.92f);
                scroll.setTranslationY(Ui.dp(ctx, 14));
                scroll.animate().alpha(1f).scaleX(1f).scaleY(1f)
                        .translationY(0).setDuration(300)
                        .setInterpolator(new PathInterpolator(
                                0.32f, 0.72f, 0.24f, 1f)).start();
            } else {
                scroll.setTranslationY(Ui.dp(ctx, 46));
                scroll.setAlpha(0f);
                scroll.animate().translationY(0).alpha(1f)
                        .setDuration(320)
                        .setInterpolator(new PathInterpolator(
                                0.32f, 0.72f, 0.24f, 1f)).start();
            }
            return dialog;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void dismissSheetOf(View v) {
        View cur = v;
        while (cur != null) {
            Object tag = cur.getTag();
            if (tag instanceof Dialog) {
                try { ((Dialog) tag).dismiss(); } catch (Throwable ignored) {}
                return;
            }
            cur = cur.getParent() instanceof View ? (View) cur.getParent() : null;
        }
    }

    static String nz(String s) { return s == null ? "" : s; }

}
