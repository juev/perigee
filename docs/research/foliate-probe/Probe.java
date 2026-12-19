package org.evsyukov.perigee.foliateprobe;

import android.app.Activity;
import android.graphics.Insets;
import android.os.Bundle;
import android.view.WindowInsets;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.IOException;

public final class Probe extends Activity {
    private static final String ROOT = "https://appassets.androidplatform.net/";
    private WebView web;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
        frame.addView(web);
        frame.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        setContentView(frame);
        WebSettings settings = web.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setBlockNetworkLoads(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.isForMainFrame() || !"blob".equals(request.getUrl().getScheme());
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.startsWith(ROOT)) {
                    String path = url.substring(ROOT.length());
                    if (path.matches("index[.]html|book[.]epub|(?:vendor/)?[a-z-]+[.]js")) {
                        String mime = path.endsWith(".js") ? "text/javascript" :
                            path.endsWith(".epub") ? "application/epub+zip" : "text/html";
                        try {
                            return new WebResourceResponse(mime, null, getAssets().open(path));
                        } catch (IOException missing) {
                            // Absent assets must not fall through to the network.
                        }
                    }
                }
                return new WebResourceResponse("text/plain", null, null);
            }
        });
        web.loadUrl(ROOT + "index.html");
    }

    @Override protected void onDestroy() {
        ((android.view.ViewGroup) web.getParent()).removeView(web);
        web.destroy();
        super.onDestroy();
    }
}
