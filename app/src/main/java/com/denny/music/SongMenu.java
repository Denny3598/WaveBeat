package com.denny.music;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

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
        if (nz(song.videoId).isEmpty()) {
            // Item bukan lagu (album/artis/playlist/podcast)
            // tidak boleh membuka menu lagu yang rusak.
            host.toast("Menu lagu tidak tersedia untuk item ini");
            return;
        }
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
                    fav ? "Hapus dari Favorit di HP ini"
                            : "Tambah ke Favorit di HP ini", fav,
                    () -> {
                        NativeData.setFavorite(ctx,
                                song.toJson().toString(), !fav);
                        boolean nowFav = NativeData.isFavorite(
                                ctx, song.videoId);
                        host.toast(nowFav == !fav
                                ? (!fav ? "Ditambah ke favorit"
                                        : "Dihapus dari favorit")
                                : "Favorit gagal diubah, coba lagi");
                    }));
            panel.addView(divider(ctx, p));
            panel.addView(menuRow(host, Ui.IconView.PLUS, "Tambah ke playlist",
                    false, () -> showPlaylists(host, song, center)));
            // Hapus dari playlist yang sedang dibuka: hanya
            // tampil bila konteks playlist ada DAN lapisan
            // data menyediakan penghapusannya, supaya tidak
            // ada tombol mati/sukses palsu.
            String ctxPlaylist = host.playlistContextId();
            if (ctxPlaylist != null && !ctxPlaylist.isEmpty()) {
                panel.addView(divider(ctx, p));
                String ctxTitle = host.playlistContextTitle();
                panel.addView(menuRow(host, Ui.IconView.TRASH,
                        "Hapus dari playlist ini", false,
                        () -> removeFromPlaylist(host, song,
                                ctxPlaylist, ctxTitle)));
            }
            // v1.7.5 (Denny): unduh lagu buat offline.
            panel.addView(divider(ctx, p));
            boolean downloaded = Downloads.isDownloaded(ctx, song.videoId);
            panel.addView(menuRow(host, Ui.IconView.DOWNLOAD,
                    downloaded ? "Hapus unduhan"
                            : Downloads.isDownloading(song.videoId)
                                    ? "Sedang diunduh…"
                                    : "Unduh untuk offline",
                    downloaded, () -> {
                        if (Downloads.isDownloading(song.videoId)) {
                            host.toast("Sedang diunduh…");
                        } else if (Downloads.isDownloaded(
                                ctx, song.videoId)) {
                            confirmDeleteDownload(host, song, center);
                        } else if (AudioFx.isOfflineMode(ctx)) {
                            host.toast("Mode offline aktif: "
                                    + "unduhan butuh internet");
                        } else if (SettingsActivity
                                .wifiOnlyDownloads(ctx)
                                && !Downloads.onWifi(ctx)) {
                            host.toast("Unduh hanya lewat Wi-Fi "
                                    + "aktif: sambungkan Wi-Fi dulu");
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
            // Lihat Album selalu ada di menu lagu; album
            // kosong dicari ketat saat dipilih (openAlbum),
            // bukan pilihannya disembunyikan.
            panel.addView(divider(ctx, p));
            panel.addView(menuRow(host, Ui.IconView.DISC,
                    "Lihat Album", false,
                    () -> openAlbum(host, song)));

            showSheet(host, panel, center);
        } catch (Throwable t) {
            host.toast("Menu lagu tidak tersedia");
        }
    }


    // ---- menu rilisan Album/Single/EP (tahan lama) ----

    private static final java.util.concurrent.atomic.AtomicInteger
            ALBUM_PLAY_GEN =
                    new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.Set<String> ALBUM_SAVING =
            java.util.Collections.synchronizedSet(
                    new java.util.HashSet<>());

    /**
     * Menu kartu Album/Single/EP di semua tempat
     * (termasuk Dengarkan lagi, yang ketuknya tetap
     * langsung memutar): Putar, Acak, Simpan ke
     * Perpustakaan, Bagikan, Lihat Artis, Lihat Album
     * (Denny 2026-12-31: di semua popup Lihat Artis
     * tepat di atas Lihat Album). Tahan lama melayang
     * di tengah; titik tiga Dengarkan lagi dari bawah.
     */
    public static void showAlbum(final Host host,
                                 final Api.Item item) {
        showAlbum(host, item, true);
    }

    public static void showAlbum(final Host host,
                                 final Api.Item item,
                                 boolean center) {
        if (host == null || item == null) return;
        final Context ctx = host.ctx();
        if (ctx == null) return;
        try {
            Ui.P p = Ui.palette(host.dark());
            LinearLayout panel = newPanel(ctx, p);
            panel.addView(menuRow(host, Ui.IconView.PLAY, "Putar",
                    false, () -> playAlbum(host, item, false)));
            panel.addView(divider(ctx, p));
            panel.addView(menuRow(host, Ui.IconView.SHUFFLE, "Acak",
                    false, () -> playAlbum(host, item, true)));
            panel.addView(divider(ctx, p));
            boolean saved = savedReleaseLocal(host, item);
            panel.addView(menuRow(host, Ui.IconView.PLUS,
                    saved ? "Hapus dari Perpustakaan"
                            : "Simpan ke Perpustakaan",
                    saved, () -> saveAlbum(host, item, !saved)));
            panel.addView(divider(ctx, p));
            panel.addView(menuRow(host, Ui.IconView.SHARE, "Bagikan",
                    false, () -> shareAlbum(host, item)));
            panel.addView(divider(ctx, p));
            panel.addView(menuRow(host, Ui.IconView.PERSON,
                    "Lihat Artis", false,
                    () -> openReleaseArtist(host, item)));
            panel.addView(divider(ctx, p));
            panel.addView(menuRow(host, Ui.IconView.DISC,
                    "Lihat Album", false,
                    () -> openReleaseAlbum(host, item)));
            showSheet(host, panel, center);
        } catch (Throwable t) {
            host.toast("Menu album tidak tersedia");
        }
    }

    /** Item rilisan dinormalisasi kind album supaya
     *  halaman yang dibuka halaman Album/Single/EP,
     *  identitas aslinya utuh. */
    private static Api.Item releaseItem(Api.Item item) {
        Api.Item out = new Api.Item();
        out.kind = "album";
        out.videoId = nz(item.videoId);
        out.title = nz(item.title);
        out.artist = InnerTube.cleanArtistText(
                nz(item.artist), nz(item.artistId));
        out.artistId = nz(item.artistId);
        out.album = InnerTube.cleanAlbumText(
                nz(item.album), nz(item.albumId));
        if (out.album.isEmpty()) out.album = nz(item.title);
        out.albumId = nz(item.albumId);
        out.thumbnail = nz(item.thumbnail);
        out.browseId = nz(item.browseId);
        out.playlistId = nz(item.playlistId);
        out.subtitle = nz(item.subtitle);
        out.params = nz(item.params);
        out.pageType = nz(item.pageType);
        out.displayArtist = InnerTube.cleanDisplayArtistText(
                nz(item.displayArtist), nz(item.artistId));
        out.explicit = item.explicit;
        if (out.browseId.isEmpty() && albumIdSane(out.albumId)) {
            out.browseId = out.albumId;
        }
        if (out.browseId.isEmpty() && !out.playlistId.isEmpty()) {
            out.browseId = "VL" + out.playlistId;
        }
        return out;
    }


    private static void openReleaseAlbum(final Host host,
                                         final Api.Item item) {
        Api.Item rel = releaseItem(item);
        if (!nz(rel.browseId).isEmpty()
                || !nz(rel.playlistId).isEmpty()) {
            host.openItem(rel);
            return;
        }
        // Kartu benih tanpa identitas halaman: cari
        // rilisan persisnya, jangan buka halaman kosong.
        host.toast("Mencari album…");
        Ui.io(() -> {
            Api.Item found = null;
            try {
                InnerTube.Song probe = new InnerTube.Song();
                probe.videoId = nz(item.videoId);
                probe.title = nz(item.title);
                probe.artist = releaseArtistName(item);
                probe.album = nz(item.title);
                found = Api.resolveAlbum(probe);
            } catch (Throwable ignored) {}
            final Api.Item result = found;
            Ui.main(() -> {
                if (!hostAlive(host)) return;
                if (result != null) host.openItem(result);
                else host.toast("Halaman album tidak ditemukan");
            });
        });
    }

    /** Putar/Acak isi rilisan. Pilihan terbaru menang:
     *  hasil muatan lama tidak membajak pilihan baru. */
    private static void playAlbum(final Host host,
                                  final Api.Item item,
                                  final boolean shuffle) {
        if (AudioFx.isOfflineMode(host.ctx())) {
            host.toast("Mode offline aktif");
            return;
        }
        final int gen = ALBUM_PLAY_GEN.incrementAndGet();
        Ui.io(() -> {
            Api.GridResult result = null;
            try {
                result = Api.browseSongsResult(releaseItem(item));
            } catch (Throwable ignored) {}
            final Api.GridResult got = result;
            Ui.main(() -> {
                if (gen != ALBUM_PLAY_GEN.get()
                        || !hostAlive(host)) return;
                List<InnerTube.Song> songs = new ArrayList<>();
                if (got != null && got.items != null) {
                    for (Api.Item c : got.items) {
                        if (c != null && "song".equals(c.kind)
                                && !nz(c.videoId).isEmpty()) {
                            songs.add(c.toSong());
                        }
                    }
                }
                if (songs.isEmpty()
                        && !nz(item.videoId).isEmpty()) {
                    // Kartu Dengarkan lagi tanpa identitas
                    // halaman: lagu benihnya tetap bisa
                    // diputar, bukan halaman kosong.
                    songs.add(item.toSong());
                }
                if (songs.isEmpty()) {
                    host.toast(got != null && got.authExpired
                            ? "Sesi berakhir. Masuk lagi lalu coba lagi"
                            : "Tidak ada lagu yang bisa diputar");
                    return;
                }
                if (got != null && (got.incomplete
                        || got.droppedCount > 0)) {
                    host.toast("Sebagian lagu belum bisa dimuat");
                }
                if (shuffle) Collections.shuffle(songs);
                host.playSongs(songs, 0);
            });
        });
    }

    /** Kunci simpanan lokal sama persis halaman detail:
     *  pemilik akun/lokal + semua alias identitas. */
    private static String savedReleaseKey(Host host,
                                          Api.Item item) {
        String owner = Auth.isLoggedIn(host.ctx())
                ? "akun-nama:" + nz(host.accountName()) : "lokal";
        java.util.TreeSet<String> ids = new java.util.TreeSet<>();
        for (String id : new String[]{nz(item.browseId),
                nz(item.playlistId), nz(item.albumId)}) {
            if (!id.isEmpty()) ids.add(id);
        }
        String key = ids.isEmpty()
                ? "judul:" + nz(item.title).trim()
                        .toLowerCase(java.util.Locale.ROOT)
                : String.join("|", ids);
        return owner + "\u0001" + key;
    }

    /** Kunci lama halaman detail bisa memuat alias ID
     *  tambahan (OLAK/MPRE); cocokkan irisan aliasnya
     *  supaya status simpan tidak beda antar tempat. */
    private static List<String> matchingSavedKeys(
            Host host, Api.Item item, JSONObject o) {
        List<String> out = new ArrayList<>();
        String owner = savedReleaseKey(host, item)
                .split("\u0001")[0] + "\u0001";
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (String id : new String[]{nz(item.browseId),
                nz(item.playlistId), nz(item.albumId)}) {
            if (!id.isEmpty()) ids.add(id);
        }
        java.util.Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (!key.startsWith(owner)) continue;
            String rest = key.substring(owner.length());
            if (ids.isEmpty()) {
                if (rest.equals("judul:" + nz(item.title).trim()
                        .toLowerCase(java.util.Locale.ROOT))) {
                    out.add(key);
                }
                continue;
            }
            for (String id : rest.split("\\|")) {
                if (ids.contains(id)) {
                    out.add(key);
                    break;
                }
            }
        }
        return out;
    }

    private static boolean savedReleaseLocal(Host host,
                                             Api.Item item) {
        try {
            JSONObject o = new JSONObject(NativeData.getRaw(
                    host.ctx(), "__saved_pages__", "{}"));
            for (String key : matchingSavedKeys(host, item, o)) {
                if (o.optBoolean(key, false)) return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void setSavedReleaseLocal(Host host,
                                             Api.Item item,
                                             boolean now) {
        try {
            String key = savedReleaseKey(host, item);
            JSONObject o = new JSONObject(NativeData.getRaw(
                    host.ctx(), "__saved_pages__", "{}"));
            JSONObject meta = new JSONObject(NativeData.getRaw(
                    host.ctx(), "__saved_pages_meta__", "{}"));
            if (!now) {
                for (String oldKey
                        : matchingSavedKeys(host, item, o)) {
                    o.put(oldKey, false);
                    meta.remove(oldKey);
                }
            }
            o.put(key, now);
            NativeData.setRaw(host.ctx(), "__saved_pages__",
                    o.toString());
            if (now) {
                JSONObject m = new JSONObject();
                m.put("kind", "album");
                m.put("browseId", nz(item.browseId));
                m.put("playlistId", nz(item.playlistId));
                m.put("albumId", nz(item.albumId));
                m.put("title", nz(item.title));
                m.put("subtitle", nz(item.subtitle));
                m.put("thumbnail", nz(item.thumbnail));
                m.put("artist", nz(item.artist));
                m.put("artistId", nz(item.artistId));
                m.put("album", InnerTube.cleanAlbumText(
                        nz(item.album), nz(item.albumId)));
                m.put("displayArtist",
                        InnerTube.cleanDisplayArtistText(
                                nz(item.displayArtist),
                                nz(item.artistId)));
                meta.put(key, m);
            } else {
                meta.remove(key);
            }
            NativeData.setRaw(host.ctx(),
                    "__saved_pages_meta__", meta.toString());
        } catch (Throwable ignored) {}
    }

    /** Simpan/hapus rilisan: akun bila masuk (mutasi
     *  server yang sama dengan tombol + halaman album,
     *  gagal dinyatakan), lokal di HP ini bila belum. */
    private static void saveAlbum(final Host host,
                                  final Api.Item item,
                                  final boolean want) {
        final String key = savedReleaseKey(host, item);
        if (!ALBUM_SAVING.add(key)) {
            host.toast("Sedang menyimpan…");
            return;
        }
        if (!Auth.isLoggedIn(host.ctx())) {
            ALBUM_SAVING.remove(key);
            setSavedReleaseLocal(host, item, want);
            host.toast(want
                    ? "Disimpan di HP ini. Masuk untuk "
                            + "menyimpan ke akun"
                    : "Dihapus dari simpanan HP ini");
            return;
        }
        Ui.io(() -> {
            Api.MutationResult r;
            try {
                r = Api.setAlbumSaved(releaseItem(item), want);
            } catch (Throwable t) {
                r = new Api.MutationResult();
            }
            final Api.MutationResult result = r;
            ALBUM_SAVING.remove(key);
            Ui.main(() -> {
                if (!hostAlive(host)) return;
                if (result.ok) {
                    setSavedReleaseLocal(host, item, want);
                    host.toast(want ? "Disimpan ke akunmu"
                            : "Dihapus dari akunmu");
                } else {
                    host.toast(result.authExpired
                            ? "Sesi berakhir. Masuk lagi lalu coba lagi"
                            : "Belum bisa menyimpan ke akun. "
                                    + "Coba lagi.");
                }
            });
        });
    }

    private static void shareAlbum(Host host, Api.Item item) {
        try {
            String title = cleanShareText(item.title);
            String artist = cleanShareText(releaseArtistName(item));
            String link = "";
            String pid = nz(item.playlistId);
            if (pid.isEmpty() && nz(item.browseId)
                    .startsWith("OLAK")) {
                pid = nz(item.browseId);
            }
            if (!pid.isEmpty()) {
                link = "\nhttps://music.youtube.com/playlist?list="
                        + android.net.Uri.encode(pid);
            } else if (albumIdSane(item.browseId)) {
                link = "\nhttps://music.youtube.com/browse/"
                        + android.net.Uri.encode(
                                nz(item.browseId));
            } else if (albumIdSane(item.albumId)) {
                link = "\nhttps://music.youtube.com/browse/"
                        + android.net.Uri.encode(
                                nz(item.albumId));
            } else if (!nz(item.videoId).isEmpty()) {
                link = "\nhttps://music.youtube.com/watch?v="
                        + android.net.Uri.encode(
                                nz(item.videoId));
            }
            if (title.isEmpty() && link.isEmpty()) {
                host.toast("Bagikan tidak tersedia");
                return;
            }
            String text = title
                    + (artist.isEmpty() ? "" : " — " + artist)
                    + link;
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, text);
            Intent chooser = Intent.createChooser(send,
                    Lang.t(host.ctx(), "Bagikan"));
            if (!(host.ctx() instanceof android.app.Activity)) {
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            host.ctx().startActivity(chooser);
        } catch (Throwable t) {
            host.toast("Bagikan tidak tersedia");
        }
    }

    /** Nama artis rilisan: field artis, atau segmen
     *  subtitle sesudah jenis/tahun (bukan jenisnya). */
    private static String releaseArtistName(Api.Item item) {
        String artist = InnerTube.cleanArtistText(
                nz(item.artist), nz(item.artistId));
        if (!artist.isEmpty()) return artist;
        String display = InnerTube.cleanDisplayArtistText(
                nz(item.displayArtist), nz(item.artistId));
        if (!display.isEmpty()) return display;
        for (String part : nz(item.subtitle)
                .split("\\s*[\\u2022\\u00b7|]\\s*")) {
            String t = part.trim();
            String low = t.toLowerCase(java.util.Locale.ROOT);
            if (t.isEmpty() || low.equals("album")
                    || low.equals("single") || low.equals("singel")
                    || low.equals("ep") || t.matches("(19|20)\\d{2}")
                    || InnerTube.isPlayCountText(t)) {
                continue;
            }
            return InnerTube.cleanArtistText(t, "");
        }
        return "";
    }

    private static void openReleaseArtist(final Host host,
                                          final Api.Item item) {
        if (artistIdSane(item.artistId)) {
            Api.Item artist = new Api.Item();
            artist.kind = "artist";
            artist.browseId = nz(item.artistId);
            artist.title = releaseArtistName(item);
            artist.artist = artist.title;
            artist.artistId = nz(item.artistId);
            host.openItem(artist);
            return;
        }
        host.toast("Mencari artis…");
        Ui.io(() -> {
            Api.Item found = null;
            try {
                InnerTube.Song probe = new InnerTube.Song();
                probe.title = nz(item.title);
                probe.artist = releaseArtistName(item);
                probe.album = nz(item.title);
                if (!probe.artist.isEmpty()) {
                    found = Api.resolveArtist(probe);
                }
                if (found == null) {
                    // Artis belum terbawa kartu: halaman
                    // rilisan sendiri yang membuktikannya.
                    Api.Detail d = Api.detail(releaseItem(item));
                    if (d != null
                            && !nz(d.artist).isEmpty()) {
                        probe.artist = InnerTube.cleanArtistText(
                                nz(d.artist), "");
                        found = Api.resolveArtist(probe);
                    }
                }
            } catch (Throwable ignored) {}
            final Api.Item result = found;
            Ui.main(() -> {
                if (!hostAlive(host)) return;
                if (result != null) host.openItem(result);
                else host.toast("Halaman artis tidak ditemukan");
            });
        });
    }

    /** Konfirmasi hapus unduhan (konsisten halaman Unduhan). */
    private static void confirmDeleteDownload(final Host host,
            final InnerTube.Song song, boolean center) {
        Context ctx = host.ctx();
        Ui.P p = Ui.palette(host.dark());
        LinearLayout panel = newPanel(ctx, p);
        TextView head = Ui.text(ctx, "Hapus unduhan?", 17, true,
                p.text);
        head.setGravity(Gravity.CENTER);
        head.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 14),
                Ui.dp(ctx, 16), Ui.dp(ctx, 4));
        panel.addView(head);
        TextView msg = Ui.text(ctx,
                nz(song.title) + " dihapus dari perangkat. "
                        + "Lagu tetap bisa diputar lewat streaming.",
                14.5f, false, p.muted);
        msg.setGravity(Gravity.CENTER);
        msg.setPadding(Ui.dp(ctx, 20), Ui.dp(ctx, 4),
                Ui.dp(ctx, 20), Ui.dp(ctx, 10));
        panel.addView(msg);
        panel.addView(menuRow(host, Ui.IconView.TRASH,
                "Hapus unduhan", false, () -> {
                    Downloads.delete(ctx, song.videoId);
                    host.toast(Downloads.isDownloaded(
                            ctx, song.videoId)
                            ? "Unduhan gagal dihapus"
                            : "Unduhan dihapus");
                }));
        panel.addView(divider(ctx, p));
        panel.addView(menuRow(host, Ui.IconView.X, "Batal",
                false, () -> {}));
        showSheet(host, panel, center);
    }

    private static boolean hostAlive(Host host) {
        Context ctx = host == null ? null : host.ctx();
        if (ctx instanceof android.app.Activity) {
            android.app.Activity a = (android.app.Activity) ctx;
            return !a.isFinishing() && !a.isDestroyed();
        }
        return ctx != null;
    }

    // ---- actions -----------------------------------------------------------

    private static void playNext(Host host, InnerTube.Song song) {
        // Tanpa antrean aktif, "Putar berikutnya" TIDAK
        // langsung memutar lagu ini sekarang (itu tugas
        // tombol Putar); jujur saja belum ada antrean.
        if (!queueActive()) {
            host.toast("Belum ada antrean aktif. "
                    + "Putar lagu dulu, lalu lagu ini bisa "
                    + "diputar berikutnya");
            return;
        }
        InnerTube.Song cur = PlayerService.currentSong();
        if (cur != null && nz(song.videoId).equals(nz(cur.videoId))) {
            host.toast("Lagu ini sedang diputar");
            return;
        }
        synchronized (PlayerService.queue) {
            int idx = PlayerService.index;
            if (idx + 1 < PlayerService.queue.size()
                    && nz(song.videoId).equals(nz(
                            PlayerService.queue.get(idx + 1)
                                    .videoId))) {
                host.toast("Sudah jadi lagu berikutnya");
                return;
            }
        }
        if (sendQueueAction(host, PlayerService.ACTION_PLAY_NEXT, song)) {
            host.toast("Akan diputar berikutnya");
        } else {
            host.toast("Gagal menambah ke antrean");
        }
    }

    private static void append(Host host, InnerTube.Song song) {
        if (!queueActive()) {
            host.toast("Belum ada antrean aktif. "
                    + "Putar lagu dulu, lalu lagu ini bisa "
                    + "ditambah ke antrean");
            return;
        }
        synchronized (PlayerService.queue) {
            for (InnerTube.Song q : PlayerService.queue) {
                if (q != null && nz(song.videoId)
                        .equals(nz(q.videoId))) {
                    host.toast("Sudah ada di antrean");
                    return;
                }
            }
        }
        if (sendQueueAction(host, PlayerService.ACTION_APPEND, song)) {
            host.toast("Ditambah ke antrean");
        } else {
            host.toast("Gagal menambah ke antrean");
        }
    }

    // ---- hapus dari playlist ----
    // setVideoId dari konteks halaman playlist dipakai
    // supaya instance yang tepat terhapus bila duplikat.

    private static final java.util.Set<String> REMOVING =
            java.util.Collections.synchronizedSet(
                    new java.util.HashSet<>());

    private static void removeFromPlaylist(final Host host,
            final InnerTube.Song song, final String playlistId,
            final String playlistTitle) {
        String key = playlistId + "|" + nz(song.videoId) + "|"
                + nz(host.setVideoIdFor(song));
        if (!REMOVING.add(key)) {
            host.toast("Sedang menghapus dari playlist\u2026");
            return;
        }
        host.toast("Menghapus dari playlist\u2026");
        Ui.io(() -> {
            Api.MutationResult r;
            try {
                r = Api.removeFromPlaylistResult(playlistId,
                        song.videoId, host.setVideoIdFor(song));
            } catch (Throwable t) {
                r = new Api.MutationResult();
            }
            final Api.MutationResult result = r;
            REMOVING.remove(key);
            Ui.main(() -> host.toast(result.ok
                    ? "Dihapus dari "
                            + (nz(playlistTitle).isEmpty()
                                    ? "playlist ini" : playlistTitle)
                    : result.authExpired
                            ? "Sesi berakhir. Masuk lagi lalu coba lagi"
                            : "Gagal menghapus dari playlist"));
        });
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

    /** Metadata server dibersihkan sebelum masuk teks
     *  bagikan: newline/kontrol tidak bisa menyusupkan
     *  baris atau tautan palsu. */
    private static String cleanShareText(String s) {
        return nz(s).replaceAll("[\\r\\n\\t\\p{Cc}]+", " ")
                .replaceAll(" {2,}", " ").trim();
    }

    private static void share(Host host, InnerTube.Song song) {
        try {
            String videoId = nz(song.videoId).trim();
            if (!videoId.matches("[A-Za-z0-9_-]+")) {
                host.toast("Tautan lagu tidak tersedia");
                return;
            }
            String title = cleanShareText(song.title);
            String artist = cleanShareText(
                    InnerTube.cleanArtistText(
                            nz(song.artist), nz(song.artistId)));
            String text = title
                    + (artist.isEmpty() ? "" : " — " + artist)
                    + "\nhttps://music.youtube.com/watch?v="
                    + android.net.Uri.encode(videoId);
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, text);
            Intent chooser = Intent.createChooser(send,
                    Lang.t(host.ctx(), "Bagikan"));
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
            item.title = InnerTube.cleanArtistText(
                    nz(song.artist), nz(song.artistId));
            item.artist = item.title;
            item.artistId = nz(song.artistId);
            host.openItem(item);
            return;
        }
        host.toast("Mencari artis…");
        Ui.io(() -> {
            Api.Item found = null;
            try { found = Api.resolveArtist(copyWithoutBadIds(song)); } catch (Throwable ignored) {}
            final Api.Item result = found;
            Ui.main(() -> {
                if (!hostAlive(host)) return;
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
            item.title = InnerTube.cleanAlbumText(
                    nz(song.album), nz(song.albumId));
            item.artist = InnerTube.cleanArtistText(
                    nz(song.artist), nz(song.artistId));
            item.artistId = nz(song.artistId);
            item.album = item.title;
            item.albumId = nz(song.albumId);
            item.displayArtist =
                    InnerTube.cleanDisplayArtistText(
                            nz(song.displayArtist),
                            nz(song.artistId));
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
                if (!hostAlive(host)) return;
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
    private static final java.util.concurrent.atomic.AtomicInteger
            RADIO_GEN = new java.util.concurrent.atomic.AtomicInteger();

    public static void startRadio(final Host host,
                                  final InnerTube.Song song) {
        if (host == null || song == null
                || nz(song.videoId).isEmpty()) return;
        // Offline dicek SEBELUM token dinaikkan: menolak
        // radio offline tidak membatalkan radio sebelumnya
        // yang sedang dimuat.
        if (AudioFx.isOfflineMode(host.ctx())) {
            host.toast("Mode offline aktif: radio tidak tersedia, "
                    + "putar lagu unduhan");
            return;
        }
        // Token pembatalan: permintaan radio terbaru menang;
        // hasil radio lama yang tiba belakangan dibuang dan
        // tidak menimpa pilihan terbaru pengguna.
        final int myGen = RADIO_GEN.incrementAndGet();
        InnerTube.Song beforeSong = PlayerService.currentSong();
        final String beforeId = beforeSong == null
                ? "" : nz(beforeSong.videoId);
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
                if (myGen != RADIO_GEN.get()) return;
                // Pengguna sudah memilih lagu lain selama radio
                // dimuat: pilihan terbaru itu jangan dibatalkan
                // oleh radio lama ini.
                InnerTube.Song chosen = PlayerService.currentSong();
                String chosenId = chosen == null
                        ? "" : nz(chosen.videoId);
                if (!chosenId.equals(beforeId)
                        && !chosenId.equals(nz(song.videoId))) {
                    host.toast("Radio dibatalkan karena lagu "
                            + "lain dipilih");
                    return;
                }
                if (result.isEmpty()) {
                    host.toast("Radio tidak tersedia untuk lagu ini");
                    return;
                }
                InnerTube.Song cur = PlayerService.currentSong();
                if (cur != null && song.videoId.equals(cur.videoId)
                        && PlayerService.instance != null) {
                    // Antrean lama hanya dipotong bila radio
                    // pengganti benar-benar punya lagu baru;
                    // hasil semua duplikat tidak mengosongkan
                    // antrean yang sedang jalan.
                    java.util.List<InnerTube.Song> fresh =
                            new ArrayList<>();
                    synchronized (PlayerService.queue) {
                        java.util.Set<String> seen =
                                new java.util.HashSet<>();
                        for (InnerTube.Song q : PlayerService.queue) {
                            seen.add(q.videoId);
                        }
                        for (InnerTube.Song r : result) {
                            if (r != null && !nz(r.videoId).isEmpty()
                                    && seen.add(r.videoId)) {
                                fresh.add(r);
                            }
                        }
                    }
                    if (fresh.isEmpty()) {
                        host.toast("Radio tidak menambah lagu "
                                + "baru untuk lagu ini");
                        return;
                    }
                    PlayerService.truncateQueueAfterCurrent();
                    synchronized (PlayerService.queue) {
                        java.util.Set<String> seen =
                                new java.util.HashSet<>();
                        for (InnerTube.Song q : PlayerService.queue) {
                            seen.add(q.videoId);
                        }
                        for (InnerTube.Song r : fresh) {
                            if (seen.add(r.videoId)) {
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
        panel.addView(menuRow(host, Ui.IconView.STAR,
                "Favorit di HP Ini", fav,
                () -> {
                    if (fav) {
                        host.toast("Sudah ada di favorit");
                    } else {
                        NativeData.setFavorite(ctx,
                                song.toJson().toString(), true);
                        host.toast(NativeData.isFavorite(
                                ctx, song.videoId)
                                ? "Ditambah ke favorit"
                                : "Favorit gagal diubah, coba lagi");
                    }
                }, fav)); // sudah favorit: sheet tetap terbuka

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

        if (!Auth.isLoggedIn(ctx)) {
            panel.removeView(loadingRow);
            TextView login = Ui.text(ctx,
                    "Masuk dulu untuk melihat playlist akunmu. "
                            + "Favorit di HP ini tetap bisa dipakai.",
                    15, false, p.muted);
            login.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 14),
                    Ui.dp(ctx, 16), Ui.dp(ctx, 6));
            panel.addView(login);
            panel.addView(menuRow(host, Ui.IconView.PERSON,
                    "Masuk ke YouTube Music", false,
                    () -> openLogin(host)));
            return;
        }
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
            Api.GridResult grid = new Api.GridResult();
            try {
                Api.GridResult got = Api.accountPlaylistsResult();
                if (got != null) grid = got;
            } catch (Throwable ignored) {}
            final List<Api.Item> result =
                    grid.items == null ? new ArrayList<>()
                            : grid.items;
            final boolean incomplete = grid.incomplete
                    || grid.failed;
            final boolean authExpired = grid.authExpired;
            Ui.main(() -> {
                if (!dialog.isShowing()) return;
                panel.removeView(loadingRow);
                // Semua playlist yang dikembalikan tampil
                // (sheet bisa digeser), tidak dipotong 30.
                int shown = 0;
                final boolean[] pickerBusy = {false};
                java.util.Set<String> seenPlaylists =
                        new java.util.HashSet<>();
                for (final Api.Item pl : result) {
                    if (pl == null) continue;
                    final String playlistId = playlistIdOf(pl);
                    if (playlistId.isEmpty()
                            || !seenPlaylists.add(playlistId)) {
                        continue;
                    }
                    shown++;
                    panel.addView(divider(ctx, p));
                    panel.addView(playlistRow(host, song, pl,
                            playlistId, dialog, pickerBusy));
                }
                if (shown == 0) {
                    // Kosong bisa berarti memang belum ada
                    // playlist ATAU muatan gagal: jangan
                    // diklaim pasti kosong, beri coba lagi.
                    TextView empty = Ui.text(ctx,
                            authExpired
                                    ? "Sesi berakhir. Masuk lagi "
                                            + "untuk melihat playlistmu."
                                    : incomplete
                                            ? "Playlist belum bisa dimuat."
                                            : "Belum ada playlist "
                                                    + "di akunmu.",
                            15, false, p.muted);
                    empty.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 14),
                            Ui.dp(ctx, 16), Ui.dp(ctx, 6));
                    panel.addView(empty);
                    panel.addView(menuRow(host, Ui.IconView.REFRESH,
                            authExpired
                                    ? "Masuk lagi" : "Coba lagi",
                            false, () -> {
                                if (authExpired) {
                                    openLogin(host);
                                } else {
                                    Api.invalidatePageCache(
                                            "library|");
                                    showPlaylists(host, song,
                                            center);
                                }
                            }));
                } else if (incomplete) {
                    TextView note = Ui.text(ctx,
                            "Sebagian playlist belum bisa dimuat. "
                                    + "Yang tampil belum tentu semuanya.",
                            13.5f, false, p.muted);
                    note.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 10),
                            Ui.dp(ctx, 16), Ui.dp(ctx, 10));
                    panel.addView(note);
                    panel.addView(menuRow(host, Ui.IconView.REFRESH,
                            "Muat ulang playlist", false, () -> {
                                Api.invalidatePageCache("library|");
                                showPlaylists(host, song, center);
                            }));
                }
            });
        });
    }

    /** Masuk langsung ke halaman login, bukan mendarat
     *  di Pengaturan tanpa penjelasan. */
    static void openLogin(Host host) {
        try {
            Intent i = new Intent(host.ctx(),
                    WebLoginActivity.class);
            if (!(host.ctx() instanceof android.app.Activity)) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            host.ctx().startActivity(i);
            // Login meluncur masuk sendiri (level konten).
            if (host.ctx() instanceof android.app.Activity) {
                ((android.app.Activity) host.ctx())
                        .overridePendingTransition(0, 0);
            }
        } catch (Throwable t) {
            host.avatarClicked();
        }
    }

    private static String playlistIdOf(Api.Item pl) {
        String id = nz(pl.playlistId);
        if (id.isEmpty()) id = nz(pl.browseId);
        if (id.startsWith("VL")) id = id.substring(2);
        return id;
    }

    /** Baris playlist: sheet tetap terbuka selama menambah;
     *  gagal = sheet tidak hilang dan bisa coba playlist
     *  lain, berhasil = sheet tertutup. */
    private static View playlistRow(final Host host,
            final InnerTube.Song song, final Api.Item pl,
            final String playlistId, final Dialog dialog,
            final boolean[] pickerBusy) {
        Context ctx = host.ctx();
        Ui.P p = Ui.palette(host.dark());
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 14),
                Ui.dp(ctx, 16), Ui.dp(ctx, 14));
        row.setMinimumHeight(Ui.dp(ctx, 48));
        Ui.IconView icon = new Ui.IconView(ctx, Ui.IconView.PLUS);
        icon.setIconColor(iconColor(Ui.IconView.PLUS));
        icon.setStrokeUnits(1.8f);
        row.addView(icon, new LinearLayout.LayoutParams(
                Ui.dp(ctx, 22), Ui.dp(ctx, 22)));
        TextView tv = Ui.oneLine(Ui.text(ctx,
                nz(pl.title).isEmpty() ? "Playlist" : pl.title,
                16.5f, false, p.text));
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tvLp.leftMargin = Ui.dp(ctx, 14);
        row.addView(tv, tvLp);
        Ui.a11y(row, "Tambah ke playlist " + nz(pl.title), null);
        Ui.ripple(row, 18, host.dark());
        row.setOnClickListener(v -> {
            // Satu mutasi per sheet: ketuk cepat dua
            // playlist tidak menambah ke keduanya.
            if (pickerBusy[0]) return;
            pickerBusy[0] = true;
            row.setAlpha(0.55f);
            tv.setText("Menambah ke " + nz(pl.title) + "\u2026");
            Ui.io(() -> {
                Api.MutationResult mut;
                try {
                    mut = Api.addToOwnedPlaylist(pl, song);
                } catch (Throwable t) {
                    mut = new Api.MutationResult();
                }
                final boolean result = mut.ok;
                final boolean authExpired = mut.authExpired;
                Ui.main(() -> {
                    if (result) {
                        if (dialog != null && dialog.isShowing()) {
                            dialog.dismiss();
                        }
                        host.toast("Ditambah ke " + nz(pl.title));
                    } else {
                        pickerBusy[0] = false;
                        row.setAlpha(1f);
                        tv.setText(nz(pl.title).isEmpty()
                                ? "Playlist" : pl.title);
                        host.toast(authExpired
                                ? "Sesi berakhir. Masuk lagi lalu coba lagi"
                                : "Gagal menambah ke "
                                        + nz(pl.title)
                                        + ". Coba lagi ya");
                    }
                });
            });
        });
        return row;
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
        return menuRow(host, iconType, label, check, action, false);
    }

    static View menuRow(final Host host, int iconType, String label,
                        boolean check, final Runnable action,
                        boolean keepOpen) {
        Context ctx = host.ctx();
        Ui.P p = Ui.palette(host.dark());
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 14),
                Ui.dp(ctx, 16), Ui.dp(ctx, 14));
        row.setMinimumHeight(Ui.dp(ctx, 48));
        // Centang = keadaan saat ini (sudah favorit/sudah
        // terunduh), bukan "aksi ini terpilih": label
        // TalkBack menyebut keadaannya, tanpa state
        // terpilih yang menempel pada aksi kebalikan.
        Ui.a11y(row, check ? label + ", aktif" : label, null);
        Ui.IconView icon = new Ui.IconView(ctx, iconType);
        icon.setIconColor(iconColor(iconType));
        icon.setStrokeUnits(1.8f);
        if (iconType == Ui.IconView.STAR) icon.setFilled(check);
        row.addView(icon,
                new LinearLayout.LayoutParams(Ui.dp(ctx, 22), Ui.dp(ctx, 22)));
        TextView tv = Ui.text(ctx, label, 16.5f, false, p.text);
        tv.setMaxLines(2);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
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
        // Ripple baris popup lagu di foreground; latar
        // frosted panel (padding 8, radius 26) tetap.
        Ui.ripple(row, 18, host.dark());
        row.setOnClickListener(v -> {
            if (!keepOpen) dismissSheetOf(v);
            if (action != null) {
                try {
                    action.run();
                } catch (Throwable t) {
                    host.toast("Aksi gagal, coba lagi");
                }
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

    private static Dialog activePopup = null;

    public static Dialog showPopup(final Context ctx, int insetBottom,
                                   final LinearLayout panel,
                                   boolean center) {
        try {
            // Ketuk ganda tidak menumpuk dua popup dengan
            // keadaan lama: popup aktif diganti, bukan
            // ditumpuk.
            if (activePopup != null && activePopup.isShowing()) {
                try { activePopup.dismiss(); }
                catch (Throwable ignored) {}
            }
            final Dialog dialog = new Dialog(ctx,
                    android.R.style.Theme_Translucent_NoTitleBar);
            activePopup = dialog;
            dialog.setOnDismissListener(d -> {
                if (activePopup == dialog) activePopup = null;
            });
            int screenH = ctx.getResources().getDisplayMetrics().heightPixels;
            MaxScroll scroll = new MaxScroll(ctx, (int) (screenH * 0.82f));
            // Panel radius 26, tapi popup panjang (diagnostik)
            // dipotong batas ScrollView yang kotak sehingga
            // sudut tampil kotak (Denny, 2026-12-29). Klip
            // viewport scroll ke radius yang sama; isi dan
            // scroll tidak berubah.
            scroll.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(),
                            view.getHeight(), Ui.dp(ctx, 26));
                }
            });
            scroll.setClipToOutline(true);
            scroll.addView(panel, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            panel.setTag(dialog);

            FrameLayout wrap = new FrameLayout(ctx);
            FrameLayout.LayoutParams wrapLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            // Lebar maksimum di layar lebar: popup tidak
            // meregang selebar tablet/foldable.
            int screenW = ctx.getResources()
                    .getDisplayMetrics().widthPixels;
            int sideMargin = center ? Ui.dp(ctx, 22) : Ui.dp(ctx, 12);
            int maxW = Ui.dp(ctx, center ? 560 : 640);
            if (screenW - sideMargin * 2 > maxW) {
                sideMargin = (screenW - maxW) / 2;
            }
            if (center) {
                wrapLp.gravity = Gravity.CENTER;
            } else {
                wrapLp.gravity = Gravity.BOTTOM;
                wrapLp.bottomMargin = insetBottom + Ui.dp(ctx, 12);
            }
            wrapLp.leftMargin = sideMargin;
            wrapLp.rightMargin = sideMargin;
            wrap.addView(scroll, wrapLp);
            wrap.setContentDescription(
                    Lang.t(ctx, "Tutup"));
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
                        NativeData.isDark(ctx));
                w.setSoftInputMode(WindowManager.LayoutParams
                        .SOFT_INPUT_ADJUST_RESIZE);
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
                        .translationY(0)
                        .setDuration(Ui.animMs(ctx, 300))
                        .setInterpolator(new PathInterpolator(
                                0.32f, 0.72f, 0.24f, 1f)).start();
            } else {
                scroll.setTranslationY(Ui.dp(ctx, 46));
                scroll.setAlpha(0f);
                scroll.animate().translationY(0).alpha(1f)
                        .setDuration(Ui.animMs(ctx, 320))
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
