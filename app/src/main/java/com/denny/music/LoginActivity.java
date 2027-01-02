package com.denny.music;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fallback sign-in screen: OAuth device-code flow (like YouTube TV).
 * Since v1.0.2 the main sign-in is the ByteBeat-style WebView login
 * (WebLoginActivity); this screen stays as "Cara lain: masuk pakai kode"
 * in case Google blocks the WebView again. It shows a short code; the
 * user opens google.com/device in the phone's real browser, signs in
 * there, and types the code. This screen polls Google in the background
 * and finishes by itself once sign-in succeeds.
 */
public class LoginActivity extends Activity {

    private TextView codeView;
    private TextView statusView;
    private Button openButton;
    private Button copyButton;
    private Button newCodeButton;

    private volatile boolean stopped = false;
    // Generasi alur kode: minta kode baru / keluar akun di
    // tengah jalan membatalkan worker lama, hasil token
    // basi tidak boleh menyelesaikan login.
    private final AtomicInteger flowToken = new AtomicInteger(0);
    private volatile Auth.DeviceCode current;
    private volatile long codeExpiresAtMs = 0;
    private int autoRenewals = 0;
    private Thread worker;

    // v1.7.6 (Denny): tema hitam di semua tempat, termasuk
    // halaman masuk pakai kode ini (dulu selalu putih).
    private int INK = Color.rgb(29, 29, 31);
    private int GREY = Color.rgb(110, 110, 115);
    private static final int BLUE = Color.rgb(26, 115, 232);
    private int CODE_BG = Color.rgb(242, 242, 247);
    private int pageBg = Color.WHITE;

    // Animasi masuk/kembali halaman seperti Pengaturan
    // (Beta v1.29.32).
    private View pageRootView;
    private boolean pageEnterPending = false;
    private boolean pageClosing = false;
    private android.widget.ImageView pageUnderImg;
    private View pageUnderDim;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.noWindowTransition(this);
        getWindow().addFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE);
        boolean dark = NativeData.isDark(this);
        Ui.P pal = Ui.palette(dark);
        INK = pal.text;
        GREY = pal.muted;
        CODE_BG = pal.surface2;
        pageBg = pal.bg;
        pageEnterPending = savedInstanceState == null
                && Ui.pageAnimEnabled(this);
        getWindow().setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(
                        pageEnterPending ? Color.TRANSPARENT
                                : pageBg));
        Ui.applySystemBars(getWindow(), dark);

        ScrollView scroll = new ScrollView(this);
        pageRootView = scroll;
        scroll.setBackgroundColor(pageBg);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(24);
        root.setPadding(pad, dp(20), pad, dp(32));
        scroll.addView(root);

        // Header: title + Tutup
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("Masuk ke YouTube Music", 20, INK, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(title);
        Button close = new Button(this);
        close.setMinHeight(dp(48));
        close.setMinWidth(dp(48));
        close.setText(Lang.t(this, "Tutup"));
        close.setTypeface(Ui.font(this, 700));
        close.setOnClickListener(v -> finish());
        bar.addView(close);
        root.addView(bar);

        TextView intro = text(
                "Login-nya lewat browser HP kamu, jadi aman dan tidak ditolak "
                        + "Google. Password kamu tidak masuk ke aplikasi ini.",
                15, GREY, false);
        intro.setPadding(0, dp(12), 0, dp(20));
        root.addView(intro);

        // The code, big
        TextView codeLabel = text("KODE KAMU", 12, GREY, true);
        codeLabel.setGravity(Gravity.CENTER);
        root.addView(codeLabel);

        codeView = text("…", 40, INK, true);
        codeView.setGravity(Gravity.CENTER);
        codeView.setLetterSpacing(0.08f);
        codeView.setTypeface(Ui.font(this, 700));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CODE_BG);
        bg.setCornerRadius(dp(16));
        codeView.setBackground(bg);
        LinearLayout.LayoutParams codeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        codeLp.topMargin = dp(8);
        codeLp.bottomMargin = dp(8);
        codeView.setLayoutParams(codeLp);
        codeView.setPadding(dp(16), dp(20), dp(16), dp(20));
        root.addView(codeView);

        copyButton = secondaryButton("Salin kode");
        copyButton.setOnClickListener(v -> {
            Auth.DeviceCode d = current;
            if (d == null
                    || System.currentTimeMillis() > codeExpiresAtMs) {
                Toast.makeText(this, "Kode belum ada atau sudah kedaluwarsa",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            ClipboardManager cm = (ClipboardManager)
                    getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                ClipData clip = ClipData.newPlainText("kode", d.userCode);
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    android.os.PersistableBundle extras =
                            new android.os.PersistableBundle();
                    extras.putBoolean(
                            android.content.ClipDescription
                                    .EXTRA_IS_SENSITIVE, true);
                    clip.getDescription().setExtras(extras);
                }
                cm.setPrimaryClip(clip);
                Toast.makeText(this, "Kode disalin", Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(copyButton);

        // Steps
        root.addView(step("1",
                "Ketuk tombol biru di bawah. Browser HP kamu akan terbuka "
                        + "ke halaman resmi Google (google.com/device)."));
        root.addView(step("2",
                "Di halaman itu, masuk dengan akun Google kamu, lalu ketik "
                        + "kode di atas dan setujui."));
        root.addView(step("3",
                "Kembali ke aplikasi ini. Tidak perlu menekan apa-apa lagi, "
                        + "aplikasi akan mendeteksi sendiri dan avatar kamu "
                        + "langsung berubah jadi foto profil akunmu."));

        openButton = new Button(this);
        openButton.setText("1. Buka google.com/device");
        openButton.setTextSize(17);
        openButton.setTypeface(Ui.font(this, 700));
        openButton.setTextColor(Color.WHITE);
        openButton.setAllCaps(false);
        GradientDrawable blue = new GradientDrawable();
        blue.setColor(BLUE);
        blue.setCornerRadius(dp(14));
        openButton.setBackground(blue);
        LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        openLp.topMargin = dp(20);
        openButton.setLayoutParams(openLp);
        openButton.setOnClickListener(v -> {
            Auth.DeviceCode d = current;
            String url = d != null
                    && Auth.isOfficialDeviceUrl(d.verificationUrl)
                    ? d.verificationUrl
                    : "https://www.google.com/device";
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception e) {
                Toast.makeText(this,
                        "Browser tidak bisa dibuka. Buka google.com/device "
                                + "sendiri di browser kamu ya",
                        Toast.LENGTH_LONG).show();
            }
        });
        root.addView(openButton);

        statusView = text("Meminta kode ke Google…", 15, GREY, false);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(0, dp(18), 0, dp(6));
        root.addView(statusView);

        newCodeButton = secondaryButton("Minta kode baru");
        newCodeButton.setVisibility(View.GONE);
        newCodeButton.setOnClickListener(v -> { autoRenewals = 0; startFlow(); });
        root.addView(newCodeButton);

        if (pageEnterPending) {
            FrameLayout stage = new FrameLayout(this);
            View dim = Ui.pageDim(this);
            pageUnderDim = dim;
            FrameLayout underHolder = Ui.pageUnderHolder(this);
            stage.addView(underHolder, Ui.matchParent());
            stage.addView(dim, Ui.matchParent());
            stage.addView(scroll, Ui.matchParent());
            View enterBlocker = Ui.pageBlocker(this);
            stage.addView(enterBlocker, Ui.matchParent());
            scroll.setTranslationX(getResources()
                    .getDisplayMetrics().widthPixels);
            setContentView(stage);
            // Luncuran mulai sekarang, gambar halaman lama
            // masuk wadah yang sudah bergeser (v1.29.38).
            Ui.takePageUnder(bmp -> {
                if (bmp == null) return;
                if (isFinishing()) {
                    bmp.recycle();
                    return;
                }
                pageUnderImg = Ui.pageUnderImage(this,
                        bmp, 0, 0);
                underHolder.addView(pageUnderImg,
                        Ui.matchParent());
            });
            Ui.pageEnter(this, scroll, dim, () -> {
                enterBlocker.setVisibility(View.GONE);
                if (!pageClosing) {
                    getWindow().setBackgroundDrawable(
                            new android.graphics.drawable
                                    .ColorDrawable(pageBg));
                }
            }, underHolder);
        } else {
            setContentView(scroll);
        }
        startFlow();
    }

    private void finishNow() {
        // Transisi sistem dimatikan SEBELUM finish
        // (Beta v1.29.38 jahitan akhir).
        Ui.noWindowTransition(this);
        super.finish();
    }

    @Override
    public void finish() {
        if (pageClosing) return;
        if (!Ui.pageAnimEnabled(this)
                || pageRootView == null) {
            finishNow();
            return;
        }
        pageClosing = true;
        getWindow().setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(
                        Color.TRANSPARENT));
        View old = pageRootView;
        if (old.getParent() instanceof ViewGroup) {
            ((ViewGroup) old.getParent()).removeView(old);
        }
        FrameLayout stage = new FrameLayout(this);
        View dim = pageUnderDim != null
                ? pageUnderDim : Ui.pageDim(this);
        if (dim.getParent() instanceof ViewGroup) {
            ((ViewGroup) dim.getParent()).removeView(dim);
        }
        dim.setAlpha(0.45f * Math.max(0f, Math.min(1f,
                1f - old.getTranslationX() / Math.max(1,
                        getResources().getDisplayMetrics()
                                .widthPixels))));
        View underView = pageUnderImg != null
                && pageUnderImg.getParent() instanceof View
                ? (View) pageUnderImg.getParent()
                : pageUnderImg;
        if (underView != null) {
            if (underView.getParent()
                    instanceof ViewGroup) {
                ((ViewGroup) underView.getParent())
                        .removeView(underView);
            }
            stage.addView(underView, Ui.matchParent());
        }
        stage.addView(dim, Ui.matchParent());
        stage.addView(old, Ui.matchParent());
        stage.addView(Ui.pageBlocker(this), Ui.matchParent());
        setContentView(stage);
        View under = pageUnderImg != null
                && pageUnderImg.getParent() instanceof View
                ? (View) pageUnderImg.getParent()
                : pageUnderImg;
        Ui.pageExitActivity(this, old, dim, this::finishNow,
                under);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (pageClosing && !isFinishing()) finishNow();
    }

    private View step(String number, String body) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(10), 0, 0);
        TextView num = text(number, 16, pageBg, true);
        num.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(INK);
        num.setBackground(circle);
        num.setLayoutParams(new LinearLayout.LayoutParams(dp(28), dp(28)));
        row.addView(num);
        TextView tv = text(body, 15, INK, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(12);
        tv.setLayoutParams(lp);
        row.addView(tv);
        return row;
    }

    private Button secondaryButton(String label) {
        Button b = new Button(this);
        b.setMinHeight(dp(48));
        b.setText(Lang.t(this, label));
        b.setTextSize(15);
        b.setAllCaps(false);
        b.setTypeface(Ui.font(this, 700));
        b.setTextColor(BLUE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        b.setLayoutParams(lp);
        return b;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(Lang.t(this, s));
        tv.setTextSize(sp);
        tv.setTextColor(color);
        tv.setTypeface(Ui.font(this, bold ? 700 : 400));
        return tv;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void setStatus(String s) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) statusView.setText(s);
        });
    }

    /** Requests a fresh code and polls until success / denial / expiry. */
    private synchronized void startFlow() {
        final int token = flowToken.incrementAndGet();
        current = null;
        codeExpiresAtMs = 0;
        final long authGen = Auth.generation();
        if (worker != null && worker != Thread.currentThread()) {
            worker.interrupt();
        }
        runOnUiThread(() -> {
            codeView.setText("…");
            newCodeButton.setVisibility(View.GONE);
            statusView.setText("Meminta kode ke Google…");
        });
        worker = new Thread(() -> {
            Auth.DeviceCode d = Auth.requestDeviceCode();
            if (stopped || token != flowToken.get()) return;
            if (d == null) {
                runOnUiThread(() -> {
                    codeView.setText("—");
                    statusView.setText("Tidak bisa meminta kode. "
                            + "Periksa koneksi internet kamu, lalu coba lagi.");
                    newCodeButton.setText("Coba lagi");
                    newCodeButton.setVisibility(View.VISIBLE);
                });
                return;
            }
            current = d;
            codeExpiresAtMs = System.currentTimeMillis()
                    + d.expiresInSec * 1000L;
            runOnUiThread(() -> {
                codeView.setText(d.userCode);
                statusView.setText("Menunggu kamu memasukkan kode di browser… "
                        + "Kode ini berlaku " + Math.max(1, d.expiresInSec / 60)
                        + " menit.");
            });

            int interval = d.intervalSec;
            int consecutiveErrors = 0;
            long deadline = System.currentTimeMillis() + d.expiresInSec * 1000L;
            while (!stopped && token == flowToken.get()
                    && System.currentTimeMillis() < deadline) {
                try { Thread.sleep(interval * 1000L); }
                catch (InterruptedException e) { return; }
                if (stopped || token != flowToken.get()) return;
                if (Auth.generation() != authGen) return;
                Auth.PollResult r = Auth.pollToken(this, d.deviceCode, authGen);
                if (stopped || token != flowToken.get()) return;
                switch (r) {
                    case SUCCESS:
                        current = null;
                        clearClipboardIfCode(d.userCode);
                        runOnUiThread(() -> {
                            Toast.makeText(this,
                                    "Berhasil masuk ke YouTube Music",
                                    Toast.LENGTH_SHORT).show();
                            setResult(RESULT_OK);
                            finish();
                        });
                        return;
                    case SLOW_DOWN:
                        interval += 5;
                        break;
                    case DENIED:
                        current = null;
                        runOnUiThread(() -> {
                            statusView.setText("Login ditolak di halaman Google. "
                                    + "Kalau itu bukan kamu yang menolak, "
                                    + "minta kode baru dan coba lagi.");
                            newCodeButton.setText("Minta kode baru");
                            newCodeButton.setVisibility(View.VISIBLE);
                        });
                        return;
                    case EXPIRED:
                        current = null;
                        if (++autoRenewals <= 3) {
                            setStatus("Kode kedaluwarsa. Meminta kode baru…");
                            startFlow();
                        } else {
                            showRetry("Kode kedaluwarsa berkali-kali. "
                                    + "Ketuk Minta kode baru bila siap.");
                        }
                        return;
                    case ERROR:
                        // ERROR bukan pending: backoff + batas,
                        // bukan poll membabi buta (F33).
                        if (++consecutiveErrors >= 5) {
                            showRetry("Koneksi bermasalah terus. "
                                    + "Periksa internet, lalu minta kode baru.");
                            return;
                        }
                        interval = Math.min(30, interval + 5);
                        setStatus("Koneksi bermasalah, mencoba lagi… "
                                + "Kode di atas tetap berlaku.");
                        break;
                    default: // PENDING: keep waiting quietly
                        consecutiveErrors = 0;
                        break;
                }
            }
            if (!stopped && token == flowToken.get()) {
                current = null;
                if (++autoRenewals <= 3) {
                    setStatus("Kode kedaluwarsa. Meminta kode baru…");
                    startFlow();
                } else {
                    showRetry("Kode kedaluwarsa berkali-kali. "
                            + "Ketuk Minta kode baru bila siap.");
                }
            }
        });
        worker.setDaemon(true);
        worker.start();
    }

    private void showRetry(String msg) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            codeView.setText("—");
            statusView.setText(msg);
            newCodeButton.setText("Minta kode baru");
            newCodeButton.setVisibility(View.VISIBLE);
        });
    }

    private void clearClipboardIfCode(String code) {
        try {
            ClipboardManager cm = (ClipboardManager)
                    getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return;
            ClipData clip = cm.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0
                    && code.equals(String.valueOf(
                            clip.getItemAt(0).getText()))) {
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    cm.clearPrimaryClip();
                } else {
                    cm.setPrimaryClip(ClipData.newPlainText("", ""));
                }
            }
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onDestroy() {
        stopped = true;
        Ui.recyclePageUnder(pageUnderImg);
        pageUnderImg = null;
        flowToken.incrementAndGet();
        Auth.DeviceCode d = current;
        current = null;
        if (d != null) clearClipboardIfCode(d.userCode);
        if (worker != null) worker.interrupt();
        super.onDestroy();
    }
}
