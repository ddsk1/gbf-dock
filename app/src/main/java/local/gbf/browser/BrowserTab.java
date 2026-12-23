package local.gbf.browser;

import android.os.Message;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;

final class BrowserTab {
    final WebView web;
    final GameClient client;
    final BrowserTab opener;
    final MainActivity activity;
    boolean start;
    String address = "";

    BrowserTab(MainActivity activity, BrowserTab opener, AssetCache cache, boolean enabled) {
        this.activity = activity;
        this.opener = opener;
        this.start = opener == null;
        web = new WebView(activity);
        web.setBackgroundColor(0xff101d30);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUseWideViewPort(true);
        client = new GameClient(activity, cache, enabled);
        client.diagnostic = opener != null && opener.client.diagnostic;
        web.setWebViewClient(client);
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView view, int value) {
                if (activity.current == BrowserTab.this) activity.updateProgress(value);
            }

            @Override public boolean onCreateWindow(WebView view, boolean dialog, boolean userGesture,
                                                    Message result) {
                if (!userGesture || activity.current != BrowserTab.this || start || result == null
                        || !(result.obj instanceof WebView.WebViewTransport)) return false;
                BrowserTab child = activity.newTab(BrowserTab.this);
                if (child == null) return false;
                // Pass a fresh WebView to Chromium. Loading a copied URL would lose window.opener.
                ((WebView.WebViewTransport)result.obj).setWebView(child.web);
                result.sendToTarget();
                return true;
            }

            @Override public void onCloseWindow(WebView view) {
                if (opener != null) activity.closeTab(BrowserTab.this);
            }
        });
        updateCookies();
    }

    void updateCookies() {
        // A blank child inherits its opener's policy only until its first navigation.
        String url = address.isEmpty() && opener != null ? opener.address : address;
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,
                activity.loginCookies() && GameClient.isLoginSite(url));
    }
}
