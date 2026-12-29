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
        back.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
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
                // Login selesai saat Google mengarahkan kembali dan
                // cookie SAPISID sudah ada (cek yang sama seperti ByteBeat).
                if (!finished && Auth.isCookieLoggedIn()) {
                    finished = true;
                    CookieManager.getInstance().flush();
                    Auth.saveCookieSession(WebLoginActivity.this);
                    setResult(RESULT_OK);
                    finish();
                }
            }
        });

        web.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(web);
        setContentView(root);

        web.loadUrl(LOGIN_URL);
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
