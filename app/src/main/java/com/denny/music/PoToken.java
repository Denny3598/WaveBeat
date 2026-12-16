package com.denny.music;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * v1.1.6 BotGuard poToken minter in a hidden WebView (BgUtils flow):
 * att/get challenge -> interpreter JS -> vm.a(program) -> snapshot
 * -> GenerateIT -> webPoSignalOutput minter -> mint(binding).
 * Minter is cached in the WebView; minting per video is fast.
 * All failures return "" and are recorded in lastStatus for diag.
 */
public class PoToken {
    public static volatile String lastStatus = "belum dicoba";
    private static WebView webView;
    private static volatile boolean ready;
    private static volatile String pendingResult;
    private static CountDownLatch pendingLatch;

    private static final String JS =
        "window.__wb={minter:null,ready:false,err:''};"
        + "async function __wbInit(){"
        + " if(window.__wb.ready) return 'ready';"
        + " const RK='O43z0dpjhgX20SCx4KAo';"
        + " const att=await (await fetch('/youtubei/v1/att/get?prettyPrint=false',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({context:{client:{clientName:'WEB',clientVersion:'2.20241201.00.00',hl:'en',gl:'US'}},engagementType:'ENGAGEMENT_TYPE_UNBOUND'})})).json();"
        + " const bg=att.bgChallenge; if(!bg) throw 'no bgChallenge';"
        + " const iu=bg.interpreterUrl.privateDoNotAccessOrElseTrustedResourceUrlWrappedValue;"
        + " const js=await (await fetch('https:'+iu)).text();"
        + " new Function(js)();"
        + " const vm=window[bg.globalName]; if(!vm||!vm.a) throw 'no vm';"
        + " let snap=null;"
        + " await vm.a(bg.program,(a,b,c,d)=>{snap=a;},true,undefined,()=>{},[[],[]],undefined,false,undefined);"
        + " if(!snap) throw 'no snapshot fn';"
        + " const wpso=[];"
        + " const resp=await new Promise((res,rej)=>{try{snap(r=>res(r),[undefined,undefined,wpso,undefined]);}catch(e){rej(e);}});"
        + " const it=await (await fetch('https://www.youtube.com/api/jnn/v1/GenerateIT',{method:'POST',headers:{'Content-Type':'application/json+protobuf','x-goog-api-key':'AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw','x-user-agent':'grpc-web-javascript/0.1'},body:JSON.stringify([RK,resp])})).json();"
        + " const tok=it[0]; if(!tok) throw 'no integrity token';"
        + " const b64=s=>{s=s.replace(/-/g,'+').replace(/_/g,'/');while(s.length%4)s+='=';const bin=atob(s);const u=new Uint8Array(bin.length);for(let i=0;i<bin.length;i++)u[i]=bin.charCodeAt(i);return u;};"
        + " const getMinter=wpso[0]; if(!getMinter) throw 'no minter fn';"
        + " window.__wb.minter=await getMinter(b64(tok));"
        + " if(typeof window.__wb.minter!=='function') throw 'minter not fn';"
        + " window.__wb.ready=true; return 'ready';"
        + "}"
        + "async function __wbMint(binding){"
        + " await __wbInit();"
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

    private static void ensureWebView(Context ctx) {
        if (webView != null) return;
        new Handler(Looper.getMainLooper()).post(() -> {
            if (webView != null) return;
            try {
                WebView wv = new WebView(ctx.getApplicationContext());
                WebSettings s = wv.getSettings();
                s.setJavaScriptEnabled(true);
                s.setDomStorageEnabled(true);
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
        pendingResult = null;
        pendingLatch = new CountDownLatch(1);
        final String b = binding.replace("'", "");
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                webView.evaluateJavascript(
                        "__wbMint('" + b + "').then(t=>WbBridge.result(t))"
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
                lastStatus = "timeout mint";
                return "";
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        }
        String r = pendingResult;
        if (r == null || r.startsWith("ERR:") || r.length() < 40) {
            lastStatus = r == null ? "kosong" : r.substring(0,
                    Math.min(60, r.length()));
            ready = false;
            return "";
        }
        ready = true;
        lastStatus = "OK (" + r.length() + " char)";
        return r;
    }
}
