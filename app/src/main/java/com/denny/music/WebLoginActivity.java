package com.denny.music;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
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
    private boolean finished = false;
    // Audit v1.20-1: SAPISID yang sudah ada sebelum login
    // dimulai (akun lama / akun yang sedang aktif) tidak
    // boleh dianggap hasil login baru. Login selesai hanya
    // bila cookie itu baru muncul/berubah, atau Google
    // mengarahkan kembali ke music.youtube.com.
    private String initialSapisid = "";
    private boolean loginLoaded = false;

    private static final int INK = Color.rgb(29, 29, 31);
    private static final int CONTROL = Color.rgb(242, 242, 247);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Halaman login Google berlatar putih: ikon hitam.
        Ui.applySystemBars(getWindow(), false);
        LinearLayout root = new LinearLayout(this);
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
        back.setOnClickListener(v -> finish());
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

        web = new WebView(this);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setUserAgentString(
                Auth.loginUserAgent(settings.getUserAgentString()));

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (finished || !loginLoaded) return;
                String sid = Auth.liveSapisid();
                if (sid.isEmpty()) return;
                boolean backAtMusic = url != null
                        && url.contains("music.youtube.com");
                boolean newCookie = initialSapisid.isEmpty()
                        || !sid.equals(initialSapisid);
                // Halaman login Google sendiri dengan cookie
                // lama yang sama BUKAN login selesai: itu
                // yang dulu memulihkan akun lama seketika.
                if (!backAtMusic && !newCookie) return;
                if (!backAtMusic && !initialSapisid.isEmpty()
                        && url != null
                        && url.contains("accounts.google.com")) {
                    // Cookie berubah di tengah alur akun:
                    // tunggu arahan kembali ke Music supaya
                    // sesi yang disimpan yang final.
                    return;
                }
                finished = true;
                CookieManager.getInstance().flush();
                Auth.saveCookieSession(WebLoginActivity.this);
                setResult(RESULT_OK);
                finish();
            }
        });

        web.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(web);
        setContentView(root);

        // Sisa logout (clear async belum tuntas / cookie
        // lama tanpa sesi tersimpan): hapus dan TUNGGU
        // terverifikasi hilang sebelum halaman Google
        // dimuat, supaya akun lama tidak muncul lagi.
        if (Auth.isCookieClearPending()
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

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        if (web != null) { web.destroy(); web = null; }
        super.onDestroy();
    }
}
