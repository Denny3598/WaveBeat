package com.denny.music;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Sign-in screen, exactly the way Denny's ByteBeat app does it
 * (LoginScreen.kt): a WebView opens Google's ServiceLogin page for
 * YouTube Music with the phone's real WebView user-agent cleaned of its
 * WebView markers ("; wv", "Version/4.0") — the fake desktop UA used in
 * v1.0.0 got blocked by Google. Sign-in is finished when the
 * music.youtube.com cookie carries SAPISID; then the cookies are flushed,
 * a copy is saved in private storage, and this screen closes so the
 * avatar can switch to the account profile photo.
 */
public class WebLoginActivity extends Activity {

    private static final String LOGIN_URL =
            "https://accounts.google.com/ServiceLogin"
                    + "?ltmpl=music&service=youtube&prompt=select_account"
                    + "&continue=https%3A%2F%2Fmusic.youtube.com%2F";

    private WebView web;
    private LinearLayout rootView;
    private TextView errorView;
    private boolean finished = false;
    // Audit v1.20-1: SAPISID yang sudah ada sebelum login
    // dimulai (akun lama / akun yang sedang aktif) tidak
    // boleh dianggap hasil login baru. Login selesai hanya
    // bila cookie itu baru muncul/berubah, atau Google
    // mengarahkan kembali ke music.youtube.com.
    private String initialSapisid = "";
    private boolean loginLoaded = false;
    // Animasi masuk/kembali halaman seperti Pengaturan
    // (Beta v1.29.32); kembali di dalam WebView tetap
    // riwayat web, tanpa animasi halaman.
    private boolean pageEnterPending = false;
    private boolean pageClosing = false;
    private android.widget.ImageView pageUnderImg;
    private View pageUnderDim;

    private static final int INK = Color.rgb(29, 29, 31);
    private static final int CONTROL = Color.rgb(242, 242, 247);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.noWindowTransition(this);
        getWindow().addFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE);
        if (savedInstanceState != null) {
            initialSapisid = savedInstanceState
                    .getString("initialSapisid", "");
            loginLoaded = savedInstanceState.getBoolean("loginLoaded");
            finished = savedInstanceState.getBoolean("finished");
        }

        pageEnterPending = savedInstanceState == null
                && Ui.pageAnimEnabled(this);
        getWindow().setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(
                        pageEnterPending ? Color.TRANSPARENT
                                : Color.WHITE));
        // Halaman login Google berlatar putih: ikon hitam.
        Ui.applySystemBars(getWindow(), false);
        LinearLayout root = new LinearLayout(this);
        rootView = root;
        root.setFitsSystemWindows(true);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        // Header: tombol kembali + judul (seperti ByteBeat)
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(12), dp(16), dp(12));

        TextView back = new TextView(this);
        back.setText("←");
        back.setTextSize(20);
        back.setTextColor(INK);
        back.setTypeface(Ui.font(this, 700));
        back.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(CONTROL);
        back.setBackground(circle);
        back.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        back.setContentDescription("Kembali");
        back.setOnClickListener(v -> goBackOrFinish());
        bar.addView(back);

        TextView title = new TextView(this);
        title.setText("Login YouTube");
        title.setTextSize(22);
        title.setTextColor(INK);
        title.setTypeface(Ui.font(this, 700));
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.leftMargin = dp(16);
        title.setLayoutParams(titleLp);
        bar.addView(title);
        root.addView(bar);

        errorView = new TextView(this);
        errorView.setText("Koneksi bermasalah. Ketuk untuk coba lagi.");
        errorView.setTextSize(15);
        errorView.setTextColor(INK);
        errorView.setGravity(Gravity.CENTER);
        errorView.setPadding(dp(24), dp(16), dp(24), dp(16));
        errorView.setVisibility(android.view.View.GONE);
        errorView.setOnClickListener(v -> {
            errorView.setVisibility(android.view.View.GONE);
            if (web != null) web.loadUrl(LOGIN_URL);
        });
        root.addView(errorView);

        web = createWebView();
        root.addView(web);
        if (pageEnterPending) {
            FrameLayout stage = new FrameLayout(this);
            View dim = Ui.pageDim(this);
            pageUnderDim = dim;
            FrameLayout underHolder = Ui.pageUnderHolder(this);
            stage.addView(underHolder, Ui.matchParent());
            stage.addView(dim, Ui.matchParent());
            stage.addView(root, Ui.matchParent());
            View enterBlocker = Ui.pageBlocker(this);
            stage.addView(enterBlocker, Ui.matchParent());
            root.setTranslationX(getResources()
                    .getDisplayMetrics().widthPixels);
            setContentView(stage);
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
            Ui.pageEnter(this, root, dim, () -> {
                enterBlocker.setVisibility(View.GONE);
                if (!pageClosing) {
                    getWindow().setBackgroundDrawable(
                            new android.graphics.drawable
                                    .ColorDrawable(
                                            Color.WHITE));
                }
            }, underHolder);
        } else {
            setContentView(root);
        }

        // Sisa logout (clear async belum tuntas / cookie
        // lama tanpa sesi tersimpan): hapus dan TUNGGU
        // terverifikasi hilang sebelum halaman Google
        // dimuat, supaya akun lama tidak muncul lagi.
        if (savedInstanceState != null && loginLoaded
                && web.restoreState(savedInstanceState) != null) {
            // State WebView pulih sesudah rotasi/recreate (E6).
        } else if (Auth.isCookieClearPending()
                || Auth.hasStaleLiveCookie(this)) {
            Auth.clearCookiesVerified(verified -> {
                if (isFinishing() || isDestroyed()) return;
                initialSapisid = Auth.liveSapisid();
                loginLoaded = true;
                web.loadUrl(LOGIN_URL);
            });
        } else {
            initialSapisid = Auth.liveSapisid();
            loginLoaded = true;
            web.loadUrl(LOGIN_URL);
        }
    }

    private static String hostOf(String url) {
        try {
            String h = new java.net.URL(url).getHost();
            return h == null ? "" : h.toLowerCase(java.util.Locale.ROOT);
        } catch (Exception e) { return ""; }
    }

    /** Login hanya alamat resmi Google/YouTube (https). */
    private static boolean loginHostAllowed(String url) {
        if (url == null || !url.startsWith("https://")) return false;
        String h = hostOf(url);
        return h.equals("accounts.google.com")
                || h.equals("music.youtube.com")
                || h.equals("www.youtube.com")
                || h.equals("youtube.com")
                || h.endsWith(".google.com")
                || h.endsWith(".youtube.com")
                || h.endsWith(".googleusercontent.com");
    }

    private WebView createWebView() {
        WebView wv = new WebView(this);
        WebSettings settings = wv.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(
                WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setUserAgentString(
                Auth.loginUserAgent(settings.getUserAgentString()));
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(
                    WebView view, WebResourceRequest req) {
                String url = req == null || req.getUrl() == null
                        ? "" : req.getUrl().toString();
                if (loginHostAllowed(url)) return false;
                // Host asing/http tidak dimuat di layar login.
                if (errorView != null) {
                    errorView.setText("Alamat login tidak resmi diblokir. "
                            + "Ketuk untuk kembali ke login Google.");
                    errorView.setVisibility(android.view.View.VISIBLE);
                }
                return true;
            }

            @Override
            public void onReceivedError(WebView view,
                    WebResourceRequest req, WebResourceError err) {
                if (req != null && req.isForMainFrame()
                        && errorView != null) {
                    errorView.setText("Koneksi bermasalah. "
                            + "Ketuk untuk coba lagi.");
                    errorView.setVisibility(android.view.View.VISIBLE);
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view,
                    android.webkit.RenderProcessGoneDetail detail) {
                // Renderer mati: buat ulang, jangan bunuh proses.
                finished = false;
                loginLoaded = true;
                initialSapisid = Auth.liveSapisid();
                int idx = rootView.indexOfChild(view);
                rootView.removeView(view);
                try { view.destroy(); } catch (Throwable ignored) {}
                web = createWebView();
                rootView.addView(web, idx < 0 ? rootView.getChildCount() : idx);
                web.loadUrl(LOGIN_URL);
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (finished || !loginLoaded) return;
                if (errorView != null) {
                    errorView.setVisibility(android.view.View.GONE);
                }
                String sid = Auth.liveSapisid();
                if (sid.isEmpty()) return;
                String host = hostOf(url);
                boolean backAtMusic = "music.youtube.com".equals(host);
                boolean newCookie = initialSapisid.isEmpty()
                        || !sid.equals(initialSapisid);
                if (!backAtMusic && !newCookie) return;
                if (!backAtMusic && !initialSapisid.isEmpty()
                        && "accounts.google.com".equals(host)) {
                    return;
                }
                finished = true;
                CookieManager.getInstance().flush();
                Auth.saveCookieSession(WebLoginActivity.this);
                setResult(RESULT_OK);
                finish();
            }
        });
        wv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return wv;
    }

    private void goBackOrFinish() {
        if (web != null && web.canGoBack()) web.goBack();
        else finish();
    }

    @Override
    public void onBackPressed() {
        goBackOrFinish();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("initialSapisid", initialSapisid);
        out.putBoolean("loginLoaded", loginLoaded);
        out.putBoolean("finished", finished);
        if (web != null) web.saveState(out);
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
        if (!Ui.pageAnimEnabled(this) || rootView == null) {
            finishNow();
            return;
        }
        pageClosing = true;
        getWindow().setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(
                        Color.TRANSPARENT));
        View old = rootView;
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
        if (web != null) web.onPause();
        super.onPause();
        if (pageClosing && !isFinishing()) finishNow();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        Ui.recyclePageUnder(pageUnderImg);
        pageUnderImg = null;
        if (web != null) {
            try {
                web.stopLoading();
                if (rootView != null) rootView.removeView(web);
                web.destroy();
            } catch (Throwable ignored) {}
            web = null;
        }
        super.onDestroy();
    }
}
