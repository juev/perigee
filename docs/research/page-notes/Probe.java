package org.evsyukov.perigee.vivlioprobe;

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
                return true;
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.startsWith(ROOT)) {
                    String path = url.substring(ROOT.length());
                    String mime = switch (path) {
                        case "index.html" -> "text/html";
                        case "vivliostyle.js" -> "text/javascript";
                        case "book/OEBPS/content.opf" -> "application/oebps-package+xml";
                        case "book/OEBPS/style.css" -> "text/css";
                        case "book/OEBPS/fonts/Literata-Variable.ttf" -> "font/ttf";
                        case "book/OEBPS/nav.xhtml", "book/OEBPS/c1.xhtml", "book/OEBPS/c2.xhtml" -> "application/xhtml+xml";
                        default -> null;
                    };
                    if (mime != null) {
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
