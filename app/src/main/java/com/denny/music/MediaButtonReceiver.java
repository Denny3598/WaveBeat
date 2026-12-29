package com.denny.music;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.view.KeyEvent;

/**
 * Tombol headset/Bluetooth saat aplikasi mati (F22):
 * meneruskan tombol media ke PlayerService, yang
 * memulihkan antrean tersimpan di onCreate. Hanya
 * tombol transport; Android Auto/Assistant tidak
 * dibangun di sini. Kandidat playback tidak disentuh.
 */
public class MediaButtonReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null
                || !Intent.ACTION_MEDIA_BUTTON.equals(
                        intent.getAction())) {
            return;
        }
        KeyEvent event = intent.getParcelableExtra(
                Intent.EXTRA_KEY_EVENT);
        if (event == null
                || event.getAction() != KeyEvent.ACTION_DOWN) {
            return;
        }
        String action;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                action = PlayerService.ACTION_PLAY;
                break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                action = PlayerService.ACTION_PAUSE;
                break;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
                action = PlayerService.ACTION_TOGGLE;
                break;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                action = PlayerService.ACTION_NEXT;
                break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                action = PlayerService.ACTION_PREV;
                break;
            case KeyEvent.KEYCODE_MEDIA_STOP:
                action = PlayerService.ACTION_STOP;
                break;
            default:
                return;
        }
        try {
            Intent service = new Intent(context,
                    PlayerService.class);
            service.setAction(action);
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(service);
            } else {
                context.startService(service);
            }
        } catch (Throwable ignored) {
            // Latar belakang dibatasi sistem: jangan crash
            // receiver; tombol berikutnya saat aplikasi
            // hidup tetap lewat MediaSession.
        }
    }
}
