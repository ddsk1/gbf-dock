package local.gbf.browser;

import android.graphics.Bitmap;
import android.net.Uri;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.Response;
import okhttp3.Request;

final class GameClient extends WebViewClient {
    private final MainActivity activity;
    private final AssetCache cache;
    private volatile boolean game;
    volatile boolean enabled;
    volatile boolean diagnostic;
    private final AtomicLong firstAsset = new AtomicLong(-1);
    private volatile long started = -1, commitMs = -1, finishMs = -1, lastAssetMs = -1;
    static final String CHECK = "https://window-check.invalid/";

    GameClient(MainActivity activity, AssetCache cache, boolean enabled) {
        this.activity = activity;
        this.cache = cache;
        this.enabled = enabled;
    }

    static boolean isLoginSite(String url) {
        HttpUrl parsed = url == null ? null : HttpUrl.parse(url);
        if (parsed == null || !parsed.isHttps() || parsed.port() != 443) return false;
        String host = parsed.host();
        return AssetPolicy.gamePage(url) || host.equals("mobage.jp") || host.endsWith(".mobage.jp")
                || host.equals("mbga.jp") || host.endsWith(".mbga.jp");
    }

    void syncPage(String url) {
        game = AssetPolicy.gamePage(url);
    }

    boolean onGamePage() { return game; }

    @Override public void onPageStarted(WebView view, String url, Bitmap icon) {
        started = android.os.SystemClock.elapsedRealtime();
        firstAsset.set(-1);
        commitMs = finishMs = lastAssetMs = -1;
        syncPage(url);
        activity.showAddress(view, url);
    }

    // The final document after a redirect can differ from the first page. getUrl is UI-only.
    private void committed(WebView view) {
        String current = view.getUrl();
        if (current == null) return;
        syncPage(current);
        activity.showAddress(view, current);
    }

    private long sinceStart() {
        long start = started;
        return start < 0 ? -1 : android.os.SystemClock.elapsedRealtime() - start;
    }

    String timing() {
        return " firstAssetMs=" + firstAsset + " commitMs=" + commitMs + " finishMs=" + finishMs
                + " lastAssetMs=" + lastAssetMs;
    }

    @Override public void onPageCommitVisible(WebView view, String url) {
        commitMs = sinceStart();
        committed(view);
    }

    @Override public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
        if (url != null && url.equals(view.getUrl())) committed(view);
    }

    @Override public void onPageFinished(WebView view, String url) {
        finishMs = sinceStart();
        committed(view);
    }

    @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        Uri uri = request.getUrl();
        if ("about:blank".equals(uri.toString())) return false;
        if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null) {
            if (request.isForMainFrame()) activity.prepareCookies(view, uri.toString());
            return false;
        }
        if (request.isForMainFrame()) activity.hint("仅支持 HTTPS 网页，未打开外部应用");
        return true;
    }

    @Override public void onReceivedError(WebView view, WebResourceRequest request,
                                           WebResourceError error) {
        if (request.isForMainFrame()) activity.hint("页面加载失败，请检查网络后刷新");
        else if (asset(request)) cache.webError.incrementAndGet();
    }

    @Override public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                               WebResourceResponse response) {
        if (!request.isForMainFrame() && asset(request)) cache.webHttp.incrementAndGet();
    }

    private static boolean asset(WebResourceRequest input) {
        return AssetPolicy.resourcePath(input.getUrl().getEncodedPath());
    }

    @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest input) {
        if (diagnostic && input.isForMainFrame() && "GET".equals(input.getMethod())) {
            String url = input.getUrl().toString();
            if (CHECK.equals(url) || (CHECK + "child").equals(url)) {
                try {
                    return new WebResourceResponse("text/html", "UTF-8",
                            activity.getAssets().open("window-test.html"));
                } catch (IOException e) { return null; }
            }
        }
        if (!enabled || input.isForMainFrame() || !"GET".equals(input.getMethod())) return null;
        cache.subresources.incrementAndGet();
        String path = input.getUrl().getEncodedPath();
        if (!AssetPolicy.resourcePath(path)) {
            String host = input.getUrl().getHost();
            if (host != null && host.endsWith(".akamaized.net")) cache.otherCdn.incrementAndGet();
            return null;
        }
        cache.assets.incrementAndGet();
        long elapsed = sinceStart();
        if (elapsed >= 0) {
            firstAsset.compareAndSet(-1, elapsed);
            lastAssetMs = elapsed;
        }
        if (path.startsWith("/assets_en/")) cache.english.incrementAndGet();
        else if (path.startsWith("/assets_jp/")) cache.japanese.incrementAndGet();
        if (!game) {
            cache.skip(AssetPolicy.Skip.PAGE);
            return null;
        }
        Response response = null;
        try {
            Request request = AssetPolicy.candidate(input.getUrl().toString(),
                    input.getMethod(), false, input.getRequestHeaders(), cache::skip);
            if (request == null) return null;
            response = cache.open(request);
            if (response == null) return null;

            Map<String,String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (String name : response.headers().names()) {
                if ("Transfer-Encoding".equalsIgnoreCase(name) || "Connection".equalsIgnoreCase(name))
                    continue;
                headers.put(name, String.join(", ", response.headers(name)));
            }
            MediaType type = response.body().contentType();
            String charset = type.charset() == null ? null : type.charset().name();
            // Images are already complete. Other response types keep their normal stream.
            return new WebResourceResponse(type.type() + "/" + type.subtype(), charset,
                    200, "OK", headers, response.body().byteStream());
        } catch (RuntimeException invalidResponse) {
            if (response != null) response.close();
            cache.fallback.incrementAndGet();
            return null;
        }
    }
}
