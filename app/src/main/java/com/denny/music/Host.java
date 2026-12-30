package com.denny.music;

import android.content.Context;
import android.view.View;

import java.util.List;

/**
 * Contract between the native shell (MainActivity / DetailActivity)
 * and the native tab/detail builders. See NATIVE-SPEC-v1.0.9.md.
 */
public interface Host {

    Context ctx();

    boolean dark();

    int insetTop();

    int insetBottom();

    /** Play a song list starting at index (queue = songs). */
    void playSongs(List<InnerTube.Song> songs, int index);

    /** Song item: play inside context. Other kinds: resolve its songs, then play. */
    void playItem(Api.Item item, List<Api.Item> context);

    /** Song item: play. Other kinds: open DetailActivity. */
    void openItem(Api.Item item);

    // Generasi tukar video->audio: ketukan video terbaru
    // selalu menang. Dulu hanya membandingkan lagu yang
    // sedang bunyi, jadi dua ketukan video berurutan
    // (belum ada yang bunyi) membuat pilihan pertama
    // yang selesai belakangan menimpa pilihan terakhir,
    // dan stop saat mencari menghidupkan lagu lagi.
    java.util.concurrent.atomic.AtomicLong VIDEO_AUDIO_GEN =
            new java.util.concurrent.atomic.AtomicLong();

    /** Rak Video musik: tukar ke versi audio resmi dulu,
     *  tidak pernah memutar versi video. */
    default void playVideoAsAudio(Api.Item item) {
        if (item == null || item.videoId == null
                || item.videoId.isEmpty()) return;
        final long gen = VIDEO_AUDIO_GEN.incrementAndGet();
        InnerTube.Song before = PlayerService.currentSong();
        String beforeId = before == null || before.videoId == null
                ? "" : before.videoId;
        Ui.io(() -> {
            Api.Item audio = Api.audioVersion(item);
            Ui.main(() -> {
                if (gen != VIDEO_AUDIO_GEN.get()) return;
                InnerTube.Song now = PlayerService.currentSong();
                String nowId = now == null || now.videoId == null
                        ? "" : now.videoId;
                // Lagu lain dipilih / pemutaran dihentikan
                // selama versi audio dicari: jangan menimpa
                // pilihan terbaru, jangan menghidupkan lagi.
                if (!nowId.equals(beforeId)
                        && !nowId.equals(item.videoId)) return;
                if (!beforeId.isEmpty() && nowId.isEmpty()) return;
                if (audio == null || audio.videoId == null
                        || audio.videoId.isEmpty()) {
                    toast("Versi audio tidak ditemukan");
                } else {
                    java.util.List<InnerTube.Song> songs =
                            new java.util.ArrayList<>();
                    songs.add(audio.toSong());
                    playSongs(songs, 0);
                }
            });
        });
    }

    void songMenu(InnerTube.Song song);

    /** Long-press: same menu, floating centre popup (v1.6.6). */
    default void songMenuLong(InnerTube.Song song) { songMenu(song); }

    /** Tahan lama kartu Album/Single/EP: menu rilisan
     *  melayang di tengah, sama di semua tempat. */
    default void albumMenuLong(Api.Item item) {
        SongMenu.showAlbum(this, item);
    }

    void toast(String msg);

    String accountName();

    String accountPhoto();

    /** Identitas akun untuk invalidasi UI/cache: berubah
     *  saat keluar/ganti akun, kosong bila belum masuk.
     *  Bawaan dari nama+foto; shell utama menimpanya
     *  dengan tanda sesi yang lebih kuat. */
    default String accountKey() {
        String name = accountName();
        String photo = accountPhoto();
        if ((name == null || name.isEmpty())
                && (photo == null || photo.isEmpty())) return "";
        return (name == null ? "" : name) + "|"
                + (photo == null ? "" : photo);
    }

    /** Playlist yang sedang dibuka (halaman detail
     *  playlist), untuk aksi "Hapus dari playlist ini"
     *  di menu lagu. Kosong di luar halaman playlist. */
    default String playlistContextId() { return ""; }

    default String playlistContextTitle() { return ""; }

    /** setVideoId instance lagu di playlist konteks
     *  (hapus instance yang tepat bila duplikat). */
    default String setVideoIdFor(InnerTube.Song song) {
        return "";
    }

    void avatarClicked();

    /** Let the shell drive dock compact/expand from this scroll view. */
    void registerScroll(View scrollView);

    interface TabPage {
        View view();

        void refresh(boolean force);

        void onShow();

        /** Back HP ditangani halaman sendiri dulu
         *  (overlay/subhalaman di dalam tab): true bila
         *  sudah ditangani, shell tidak pindah tab. */
        default boolean handleBack() { return false; }
    }
}
