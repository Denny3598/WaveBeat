package com.denny.music;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * v1.1.9 BotGuard poToken minter. v1.1.6 did every fetch inside
 * the hidden WebView and died with "TypeError: Failed to fetch"
 * on Denny's phone (CORS/origin from loadDataWithBaseURL).
 * Now att/get, interpreter JS and GenerateIT run over native
 * HTTP; the WebView only executes the BotGuard VM, snapshot and
 * minter (real browser signals), with data passed in. Minter is
 * cached in the WebView; later mints are one evaluateJavascript.
 * lastStatus records the stage reached for diagnostics.
 */
public class PoToken {
    public static volatile String lastStatus = "belum dicoba";
    private static WebView webView;
    private static volatile boolean minterReady;
    private static volatile String pendingResult;
    private static CountDownLatch pendingLatch;

    private static final String RK = "O43z0dpjhgX20SCx4KAo";
    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36"
            + " (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    // Stage JS kept in the WebView. No fetch() anywhere: all data
    // arrives from native code, results leave via WbBridge.
    // v1.2.0: exact BgUtils BotGuardClient.load() flow. vm.a is
    // NOT a promise: it returns [syncSnapshotFunction] and calls
    // the setup callback ASYNC with (asyncSnapshotFunction,
    // shutdownFunction, passEventFunction, checkCameraFunction).
    // v1.1.9 awaited vm.a and checked the callback arg at once,
    // before the callback fired -> "no snapshot fn". Now we wait
    // on the callback itself (DeferredPromise in BgUtils), pass
    // the 5 loggerFunctions + telemetry callback like BgUtils,
    // and record callback arg types for diagnostics.
    private static final String JS =
        "window.__wb={minter:null,wpso:null,diag:''};"
        + "async function __wbStage1(interpJs,globalName,program){"
        + " new Function(interpJs)();"
        + " const vm=window[globalName]; if(!vm||!vm.a) throw 'no vm';"
        + " const loggerFunctions=[()=>{},()=>{},()=>{},()=>{},()=>{}];"
        + " const telemetry=()=>{};"
        + " let syncSnap=null;"
        + " const fns=await new Promise((resolve,reject)=>{"
        + "  const to=setTimeout(()=>reject('vm callback timeout diag='+window.__wb.diag),8000);"
        + "  try{"
        + "   const ret=vm.a(program,"
        + "    (asyncSnap,shutdown,passEvent,checkCamera)=>{"
        + "     window.__wb.diag=[asyncSnap,shutdown,passEvent,checkCamera].map(x=>typeof x).join(',');"
        + "     clearTimeout(to);"
        + "     resolve({asyncSnap:asyncSnap,shutdown:shutdown,passEvent:passEvent,checkCamera:checkCamera});"
        + "    },"
        + "    true,undefined,telemetry,[[],[]],undefined,false,loggerFunctions);"
        + "   syncSnap=(ret&&ret[0])||null;"
        + "   window.__wb.diag+=' ret='+(Array.isArray(ret)?'array'+ret.length:typeof ret)"
        + "    +' sync='+typeof syncSnap;"
        + "  }catch(e){clearTimeout(to);reject(e);}"
        + " });"
        + " const snap=fns.asyncSnap;"
        + " if(typeof snap!=='function') throw 'no snapshot fn types='+window.__wb.diag;"
        + " window.__wb.wpso=[];"
        + " let resp=await new Promise((res)=>{"
        + "  const to=setTimeout(()=>res(null),8000);"
        + "  try{snap(r=>{clearTimeout(to);res(r);},"
        + "   [undefined,undefined,window.__wb.wpso,undefined]);}"
        + "  catch(e){clearTimeout(to);res(null);}});"
        + " if(!resp&&typeof syncSnap==='function'){"
        + "  try{resp=await syncSnap([undefined,undefined,window.__wb.wpso,undefined]);}catch(e){}"
        + " }"
        + " if(!resp) throw 'snapshot empty types='+window.__wb.diag"
        + "  +' wpso='+window.__wb.wpso.length;"
        + " return resp;"
        + "}"
        + "async function __wbStage2(itB64){"
        + " const getMinter=window.__wb.wpso&&window.__wb.wpso[0];"
        + " if(!getMinter) throw 'no minter fn (wpso kosong)';"
        + " const s=itB64.replace(/-/g,'+').replace(/_/g,'/');"
        + " const bin=atob(s); const u=new Uint8Array(bin.length);"
        + " for(let i=0;i<bin.length;i++)u[i]=bin.charCodeAt(i);"
        + " window.__wb.minter=await getMinter(u);"
        + " if(typeof window.__wb.minter!=='function') throw 'minter not fn';"
        + " return 'ready';"
        + "}"
        + "async function __wbMint(binding){"
        + " const r=await window.__wb.minter(new TextEncoder().encode(binding));"
        + " if(!r) throw 'mint empty';"
        + " let bin=''; const u=new Uint8Array(r);"
        + " for(let i=0;i<u.length;i++) bin+=String.fromCharCode(u[i]);"
        + " return btoa(bin).replace(/\\+/g,'-').replace(/\\//g,'_').replace(/=+$/,'');"
        + "}";

    public static class Bridge {
        @JavascriptInterface
        public void result(String value) {
            pendingResult = value;
            CountDownLatch l = pendingLatch;
            if (l != null) l.countDown();
        }
    }

    private static String http(String url, String body,
                               String contentType, String apiKey)
            throws Exception {
        HttpURLConnection c =
                (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", UA);
        if (body != null) {
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", contentType);
            if (apiKey != null) {
                c.setRequestProperty("x-goog-api-key", apiKey);
                c.setRequestProperty("x-user-agent",
                        "grpc-web-javascript/0.1");
            }
            try (OutputStream os = c.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream()
                : c.getInputStream();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        }
        String text = bos.toString("UTF-8");
        if (code >= 400) throw new Exception("HTTP " + code);
        return text;
    }

    private static void ensureWebView(Context ctx) {
        if (webView != null) return;
        new Handler(Looper.getMainLooper()).post(() -> {
            if (webView != null) return;
            try {
                WebView wv = new WebView(ctx.getApplicationContext());
                WebSettings s = wv.getSettings();
                s.setJavaScriptEnabled(true);
                s.setDomStorageEnabled(true);
                s.setUserAgentString(UA);
                s.setMixedContentMode(
                        WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
                wv.addJavascriptInterface(new Bridge(), "WbBridge");
                wv.loadDataWithBaseURL("https://www.youtube.com/",
                        "<html><head></head><body><script>" + JS
                                + "</script></body></html>",
                        "text/html", "utf-8", null);
                webView = wv;
            } catch (Throwable t) {
                lastStatus = "webview gagal";
            }
        });
    }

    /** Run a JS promise expr in the WebView, wait for bridge. */
    private static String evalAwait(String expr, long deadline) {
        pendingResult = null;
        pendingLatch = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                webView.evaluateJavascript(
                        expr + ".then(t=>WbBridge.result(''+t))"
                                + ".catch(e=>WbBridge.result('ERR:'+e))",
                        null);
            } catch (Throwable t) {
                pendingResult = "ERR:eval";
                CountDownLatch l = pendingLatch;
                if (l != null) l.countDown();
            }
        });
        try {
            long wait = Math.max(1, deadline - System.currentTimeMillis());
            if (!pendingLatch.await(wait, TimeUnit.MILLISECONDS)) {
                return "ERR:timeout";
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "ERR:interrupted";
        }
        return pendingResult == null ? "ERR:kosong" : pendingResult;
    }

    private static boolean initMinter(long deadline) {
        try {
            lastStatus = "att/get…";
            String attBody = "{\"context\":{\"client\":{"
                    + "\"clientName\":\"WEB\","
                    + "\"clientVersion\":\"2.20241201.00.00\","
                    + "\"hl\":\"en\",\"gl\":\"US\"}},"
                    + "\"engagementType\":\"ENGAGEMENT_TYPE_UNBOUND\"}";
            JSONObject att = new JSONObject(http(
                    "https://www.youtube.com/youtubei/v1/att/get"
                            + "?prettyPrint=false",
                    attBody, "application/json", null));
            JSONObject bg = att.optJSONObject("bgChallenge");
            if (bg == null) { lastStatus = "att: no bgChallenge"; return false; }
            String iu = bg.getJSONObject("interpreterUrl")
                    .getString("privateDoNotAccessOrElseTrusted"
                            + "ResourceUrlWrappedValue");
            String globalName = bg.getString("globalName");
            String program = bg.getString("program");
            lastStatus = "interpreter…";
            String interpJs = http("https:" + iu, null, null, null);
            lastStatus = "vm/snapshot…";
            String resp = evalAwait("__wbStage1("
                    + JSONObject.quote(interpJs) + ","
                    + JSONObject.quote(globalName) + ","
                    + JSONObject.quote(program) + ")", deadline);
            if (resp.startsWith("ERR:")) {
                lastStatus = "snapshot " + resp.substring(0,
                        Math.min(50, resp.length()));
                return false;
            }
            lastStatus = "GenerateIT…";
            String itBody = new JSONArray().put(RK).put(resp).toString();
            String itText = null;
            String[] endpoints = {
                "https://jnn-pa.googleapis.com/$rpc/"
                        + "google.internal.waa.v1.Waa/GenerateIT",
                "https://www.youtube.com/api/jnn/v1/GenerateIT"};
            for (String ep : endpoints) {
                try {
                    itText = http(ep, itBody,
                            "application/json+protobuf",
                            "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw");
                    JSONArray arr = new JSONArray(itText);
                    if (arr.length() > 0 && !arr.isNull(0)) {
                        itText = arr.getString(0);
                        break;
                    }
                    itText = null;
                } catch (Throwable ignored) { itText = null; }
            }
            if (itText == null || itText.isEmpty()) {
                lastStatus = "GenerateIT kosong/ditolak";
                return false;
            }
            lastStatus = "minter…";
            String r2 = evalAwait("__wbStage2("
                    + JSONObject.quote(itText) + ")", deadline);
            if (!"ready".equals(r2)) {
                lastStatus = "minter " + r2.substring(0,
                        Math.min(50, r2.length()));
                return false;
            }
            minterReady = true;
            return true;
        } catch (Throwable t) {
            lastStatus = "init ERR:" + t.getClass().getSimpleName()
                    + " " + String.valueOf(t.getMessage());
            if (lastStatus.length() > 70) {
                lastStatus = lastStatus.substring(0, 70);
            }
            return false;
        }
    }

    /** Blocking; call off-main. Returns poToken or "". */
    public static synchronized String mint(Context ctx, String binding,
                                           long timeoutMs) {
        if (ctx == null || binding == null || binding.isEmpty()) return "";
        ensureWebView(ctx);
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (webView == null
                && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(50); } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); return "";
            }
        }
        if (webView == null) { lastStatus = "webview tidak siap"; return ""; }
        // Give the page a moment to define the stage functions.
        try { Thread.sleep(150); } catch (InterruptedException ignored) {}
        if (!minterReady && !initMinter(deadline)) return "";
        String b = binding.replace("'", "").replace("\\", "");
        String r = evalAwait("__wbMint('" + b + "')", deadline);
        if (r.startsWith("ERR:") || r.length() < 40) {
            lastStatus = "mint " + r.substring(0,
                    Math.min(50, r.length()));
            minterReady = false;
            return "";
        }
        lastStatus = "OK (" + r.length() + " char)";
        return r;
    }
}
