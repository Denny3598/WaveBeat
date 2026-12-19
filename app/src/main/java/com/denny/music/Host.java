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

    void songMenu(InnerTube.Song song);

    /** Long-press: same menu, floating centre popup (v1.6.6). */
    default void songMenuLong(InnerTube.Song song) { songMenu(song); }

    void toast(String msg);

    String accountName();

    String accountPhoto();

    void avatarClicked();

    /** Let the shell drive dock compact/expand from this scroll view. */
    void registerScroll(View scrollView);

    interface TabPage {
        View view();

        void refresh(boolean force);

        void onShow();
    }
}
