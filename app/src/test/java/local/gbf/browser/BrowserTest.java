package local.gbf.browser;

import android.net.Uri;
import android.view.View;
import android.view.MotionEvent;
import android.content.SharedPreferences;
import android.os.Message;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.widget.TextView;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Collections;
import java.util.Map;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class BrowserTest {
    private static WebResourceRequest resource(String url) {
        return new WebResourceRequest() {
            public Uri getUrl() { return Uri.parse(url); }
            public boolean isForMainFrame() { return false; }
            public boolean isRedirect() { return false; }
            public boolean hasGesture() { return false; }
            public String getMethod() { return "GET"; }
            public Map<String,String> getRequestHeaders() {
                return Collections.singletonMap("Origin", "https://game.granbluefantasy.jp");
            }
        };
    }

    @Test public void liveResourceThroughWebViewClient() throws Exception {
        String url = System.getProperty("gbf.live");
        Assume.assumeNotNull(url);
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = activity.get();
            AssetCache session = new AssetCache(Files.createTempDirectory("asset-test").toFile());
            try {
                GameClient client = new GameClient(a, session, true);
                WebResourceRequest input = resource(url);
                client.onPageStarted(null, "https://example.org/", null);
                assertNull(client.shouldInterceptRequest(null, input));
                client.onPageStarted(null, AssetPolicy.HOME, null);
                assertNull(client.shouldInterceptRequest(null, resource(AssetPolicy.HOME + "rest/raid")));
                byte[] first = null;
                for (int i=0; i<2; ++i) {
                    WebResourceResponse response = client.shouldInterceptRequest(null, input);
                    assertNotNull(response);
                    assertEquals(200, response.getStatusCode());
                    assertEquals("image/png", response.getMimeType());
                    assertEquals("https://game.granbluefantasy.jp",
                            response.getResponseHeaders().get("Access-Control-Allow-Origin"));
                    try (InputStream in = response.getData()) {
                        byte[] data = in.readAllBytes();
                        assertTrue(data.length > 8);
                        assertEquals(0x89, data[0] & 255);
                        if (i == 0) first = data;
                        else assertArrayEquals(first, data);
                    }
                }
                client.enabled = false;
                assertNull(client.shouldInterceptRequest(null, input));
                assertEquals(1, session.network.get());
                assertEquals(1, session.local.get()+session.images.hits.get());
                assertEquals(0, session.fallback.get());
            } finally {
                session.disk.delete();
                Files.deleteIfExists(session.disk.directory().toPath());
            }
        }
    }

    @Test public void localizedAssetsReachTheSamePolicyWithoutMixingLanguages() throws Exception {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = activity.get();
            AssetCache session = new AssetCache(Files.createTempDirectory("asset-language").toFile());
            try {
                GameClient client = new GameClient(a, session, true);
                client.syncPage(AssetPolicy.HOME);
                for (String root : new String[] {"assets", "assets_en", "assets_jp"}) {
                    assertNull(client.shouldInterceptRequest(null, resource(
                            "https://prd-game-a-granbluefantasy.akamaized.net/" + root + "/img/a.png?token=x")));
                }
                assertEquals(3, session.assets.get());
                assertEquals(1, session.english.get());
                assertEquals(1, session.japanese.get());
                assertEquals(3, session.count(AssetPolicy.Skip.PATH));
                assertEquals(0, session.network.get());
            } finally {
                session.disk.delete();
                Files.deleteIfExists(session.disk.directory().toPath());
            }
        }
    }

    @Test public void newDocumentResetsAssetTimingWithoutRecordingUrls() {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            GameClient client = activity.get().current.client;
            WebView web = activity.get().current.web;
            client.onPageStarted(web, AssetPolicy.HOME, null);
            client.shouldInterceptRequest(web, resource(AssetPolicy.HOME + "assets/a.png?token=private"));
            client.onPageCommitVisible(web, AssetPolicy.HOME);
            client.onPageFinished(web, AssetPolicy.HOME);
            assertFalse(client.timing().contains("=-1"));
            assertFalse(client.timing().contains("private"));
            client.onPageStarted(web, AssetPolicy.HOME, null);
            assertEquals(" firstAssetMs=-1 commitMs=-1 finishMs=-1 lastAssetMs=-1", client.timing());
        }
    }

    @Test public void redirectsAndHistoryRefreshPageEligibility() {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = activity.get();
            GameClient client = a.current.client;
            WebView web = a.current.web;
            a.navigate(AssetPolicy.HOME);
            assertTrue(client.onGamePage());
            client.onPageStarted(web, "https://connect.mobage.jp/", null);
            assertFalse(client.onGamePage());
            web.loadUrl(AssetPolicy.HOME + "#mypage");
            client.onPageFinished(web, "https://connect.mobage.jp/");
            assertTrue(client.onGamePage());
            assertEquals(AssetPolicy.HOME + "#mypage", a.current.address);
            web.loadUrl("https://example.org/");
            client.onPageCommitVisible(web, "https://example.org/");
            assertFalse(client.onGamePage());
            client.onPageFinished(web, AssetPolicy.HOME);
            assertFalse(client.onGamePage());
            web.loadUrl(QuickLinks.MOBAGE + "#quest");
            client.doUpdateVisitedHistory(web, web.getUrl(), false);
            assertTrue(client.onGamePage());
            client.doUpdateVisitedHistory(web, "https://example.org/", false);
            assertTrue(client.onGamePage());
        }
    }

    @Test public void startPageAndShortcuts() {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = activity.get();
            assertEquals("local.gbf.browser", a.getPackageName());
            assertEquals("GBF Dock", a.getString(R.string.app_name));
            assertTrue(a.current.start);
            WebView web = a.current.web;
            assertEquals(View.GONE, a.originRow.getVisibility());
            View pageContainer = (View) web.getParent();
            assertEquals(pageContainer, ((android.view.ViewGroup)pageContainer.getParent()).getChildAt(0));
            assertTrue(web.getSettings().getJavaScriptEnabled());
            assertTrue(web.getSettings().getDomStorageEnabled());
            assertFalse(web.getSettings().getAllowFileAccess());
            assertFalse(web.getSettings().getAllowContentAccess());
            assertTrue(web.getSettings().supportMultipleWindows());
            assertEquals(5, a.bar.activeRow().getChildCount());
            assertEquals("菜单", ((TextView)a.bar.activeRow().getChildAt(4)).getText().toString());
            a.navigate(QuickLinks.MOBAGE);
            assertEquals(QuickLinks.MOBAGE, shadowOf(web).getLastLoadedUrl());
            a.showAddress(web,"https://ssl.sp.mbga.jp/");
            assertEquals(View.VISIBLE, a.originRow.getVisibility());
            assertEquals(a.originRow, ((android.view.ViewGroup)pageContainer.getParent()).getChildAt(1));
            a.navigate(AssetPolicy.HOME);
            assertEquals(View.GONE, a.originRow.getVisibility());
            assertEquals(AssetPolicy.HOME, shadowOf(web).getLastLoadedUrl());
            a.bar.activeRow().getChildAt(1).performClick();
            assertEquals(1, shadowOf(web).getReloadInvocations());
            a.toggleBar();
            assertSame(a.bar.links, a.bar.activeRow());
            assertEquals(5, a.bar.activeRow().getChildCount());
            a.bar.activeRow().getChildAt(2).performClick();
            assertEquals(AssetPolicy.HOME + "#quest/assist", shadowOf(web).getLastLoadedUrl());
            a.links.swap(2,1);
            assertEquals("救援", a.links.label(1));
            assertEquals(AssetPolicy.HOME + "#quest", a.links.url(2));
            a.toggleBar();
            a.bar.activeRow().getChildAt(3).performLongClick();
            assertEquals(2,a.tabs.size());
            assertTrue(a.current.start);
            a.closeTab(a.current);
            assertSame(web, a.current.web);
            assertEquals(AssetPolicy.HOME + "#quest/assist", shadowOf(web).getLastLoadedUrl());
        }
    }

    @Test public void popupKeepsOpenerAndClosesToIt() {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = activity.get();
            a.navigate(AssetPolicy.HOME);
            BrowserTab original = a.current;
            WebChromeClient chrome = shadowOf(original.web).getWebChromeClient();
            WebView.WebViewTransport transport = original.web.new WebViewTransport();
            Message result = Message.obtain(new Handler(Looper.getMainLooper()), 10, transport);
            assertFalse(chrome.onCreateWindow(original.web, false, false, result));
            assertTrue(chrome.onCreateWindow(original.web, false, true, result));
            assertSame(transport.getWebView(), a.current.web);
            assertSame(original, a.current.opener);
            assertEquals(View.GONE, original.web.getVisibility());
            assertEquals(2, a.tabs.size());
            a.closeTab(original);
            assertEquals(2, a.tabs.size());
            BrowserTab child = a.current;
            child.client.onPageStarted(child.web, "https://connect.mobage.jp/", null);
            assertEquals("https://connect.mobage.jp/", child.address);
            assertEquals(View.VISIBLE, a.originRow.getVisibility());
            shadowOf(child.web).getWebChromeClient().onCloseWindow(child.web);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, a.tabs.size());
            assertSame(original, a.current);
            assertEquals(View.GONE, a.originRow.getVisibility());
            assertEquals(View.VISIBLE, original.web.getVisibility());
            assertEquals(AssetPolicy.HOME, shadowOf(original.web).getLastLoadedUrl());
        }
    }

    @Test public void swipingDoesNotClickAndUpgradePreservesPreferences() {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class)) {
            MainActivity a = activity.get();
            SharedPreferences prefs = a.getSharedPreferences("browser", 0);
            String saved = AssetPolicy.HOME + "#quest";
            prefs.edit().putString("shortcut", saved).putBoolean("thirdParty",false).commit();
            activity.setup();
            assertEquals(saved, a.links.url(4));
            assertFalse(a.loginCookies());
            a.bar.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY));
            a.bar.layout(0,0,900,120);
            long now = android.os.SystemClock.uptimeMillis();
            for (int i=0; i<4; i++) {
                int action = i == 0 ? MotionEvent.ACTION_DOWN :
                        i == 3 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
                MotionEvent event = MotionEvent.obtain(now,now+i*25,action,640-150*i,50,0);
                a.bar.dispatchTouchEvent(event);
                event.recycle();
            }
            shadowOf(Looper.getMainLooper()).idle();
            assertSame(a.bar.links, a.bar.activeRow());
            assertTrue(a.current.start);
            assertEquals(1,a.tabs.size());
            assertEquals("快捷页", ((TextView)a.bar.activeRow().getChildAt(4)).getText().toString());
            assertNull(org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog());
        }
    }

    private static void measure(View v, int width, int height) {
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, width, height);
    }

    private static void touch(View v, int action, float x, float y) {
        long now = android.os.SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(now, now, action, x, y, 0);
        try { v.dispatchTouchEvent(event); } finally { event.recycle(); }
    }

    // ShadowWebView does not lay out a Chromium surface. Give the real gesture parent
    // a touch-consuming child, while scrolling and reload still use the selected WebView.
    private static void attachTouchSurface(MainActivity a) {
        View surface = new View(a);
        surface.setOnTouchListener((v, event) -> true);
        a.pages.addView(surface, -1, -1);
        measure(a.pages, 900, 1800);
        assertEquals(900, surface.getWidth());
    }

    private static void pull(MainActivity a, int distance, int end) {
        touch(a.pages, MotionEvent.ACTION_DOWN, 320, 120);
        touch(a.pages, MotionEvent.ACTION_MOVE, 320, 120 + distance / 2f);
        touch(a.pages, MotionEvent.ACTION_MOVE, 320, 120 + distance);
        touch(a.pages, end, 320, 120 + distance);
    }

    @Test public void pullOnlyReloadsAtTopAndOncePerGesture() {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = activity.get();
            WebView web = a.current.web;
            attachTouchSurface(a);
            pull(a, 550, MotionEvent.ACTION_UP);
            assertEquals(0, shadowOf(web).getReloadInvocations());
            a.navigate(AssetPolicy.HOME);
            measure(a.pages, 900, 1800);
            pull(a, 35, MotionEvent.ACTION_UP);
            pull(a, 550, MotionEvent.ACTION_CANCEL);
            touch(a.pages, MotionEvent.ACTION_DOWN, 120, 100);
            touch(a.pages, MotionEvent.ACTION_MOVE, 720, 110);
            touch(a.pages, MotionEvent.ACTION_UP, 720, 660);
            assertEquals(0, shadowOf(web).getReloadInvocations());
            web.scrollTo(0, 155);
            assertEquals(155, web.getScrollY());
            pull(a, 550, MotionEvent.ACTION_UP);
            assertEquals(0, shadowOf(web).getReloadInvocations());
            web.scrollTo(0, 0);
            a.getSharedPreferences("browser", 0).edit().putBoolean("pullRefresh", false).commit();
            pull(a, 550, MotionEvent.ACTION_UP);
            assertEquals(0, shadowOf(web).getReloadInvocations());
            a.getSharedPreferences("browser", 0).edit().putBoolean("pullRefresh", true).commit();
            assertTrue(a.current.client.onGamePage());
            assertFalse(web.canScrollVertically(-1));
            assertEquals(0, web.getScrollY());
            assertEquals(View.VISIBLE, web.getVisibility());
            pull(a, 550, MotionEvent.ACTION_UP);
            assertEquals(1, shadowOf(web).getReloadInvocations());
            a.current.client.onPageFinished(web, AssetPolicy.HOME);
            pull(a, 550, MotionEvent.ACTION_UP);
            assertEquals(2, shadowOf(web).getReloadInvocations());
        }
    }

    @Test public void onePullScrollsToTopThenRefreshesWithoutLiftingFinger() {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = activity.get();
            a.navigate(AssetPolicy.HOME);
            WebView web = a.current.web;
            attachTouchSurface(a);
            View child = a.pages.getChildAt(a.pages.getChildCount() - 1);
            java.util.List<Integer> events = new java.util.ArrayList<>();
            child.setOnTouchListener((v, e) -> {
                events.add(e.getActionMasked());
                if (e.getActionMasked() == MotionEvent.ACTION_MOVE) web.scrollTo(0, 0);
                return true;
            });
            web.scrollTo(0, 155);
            touch(a.pages, MotionEvent.ACTION_DOWN, 320, 100);
            touch(a.pages, MotionEvent.ACTION_MOVE, 320, 300);
            assertEquals(0, web.getScrollY());
            touch(a.pages, MotionEvent.ACTION_MOVE, 320, 740);
            assertEquals(0, shadowOf(web).getReloadInvocations());
            touch(a.pages, MotionEvent.ACTION_UP, 320, 750);
            assertEquals(1, shadowOf(web).getReloadInvocations());
            assertEquals(java.util.Arrays.asList(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE,
                    MotionEvent.ACTION_CANCEL), events);
        }
    }

    @Test public void distanceSpentScrollingDoesNotArmRefresh() {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = activity.get();
            a.navigate(AssetPolicy.HOME);
            attachTouchSurface(a);
            WebView web = a.current.web;
            web.scrollTo(0, 515);
            touch(a.pages, MotionEvent.ACTION_DOWN, 300, 120);
            touch(a.pages, MotionEvent.ACTION_MOVE, 300, 640);
            web.scrollTo(0, 0);
            touch(a.pages, MotionEvent.ACTION_MOVE, 300, 660);
            touch(a.pages, MotionEvent.ACTION_UP, 300, 665);
            assertEquals(0, shadowOf(web).getReloadInvocations());
        }
    }

    @Test public void firstPullWorksWhenChildClaimsGestureOrTopArrivesAtRelease() {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = activity.get();
            a.navigate(AssetPolicy.HOME);
            attachTouchSurface(a);
            View child = a.pages.getChildAt(a.pages.getChildCount() - 1);
            child.setOnTouchListener((v, e) -> {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN)
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            });
            WebView web = a.current.web;
            pull(a, 550, MotionEvent.ACTION_UP);
            assertEquals(1, shadowOf(web).getReloadInvocations());
            web.scrollTo(0, 1);
            touch(a.pages, MotionEvent.ACTION_DOWN, 300, 120);
            touch(a.pages, MotionEvent.ACTION_MOVE, 300, 500);
            web.scrollTo(0, 0);
            touch(a.pages, MotionEvent.ACTION_UP, 300, 670);
            assertEquals(2, shadowOf(web).getReloadInvocations());
        }
    }

    @Test public void newPullReloadsWhilePreviousNavigationIsStillLoading() {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = activity.get();
            a.navigate(AssetPolicy.HOME);
            attachTouchSurface(a);
            WebView web = a.current.web;
            // No onPageFinished, clock advance or animation completion between gestures.
            for (int i = 1; i <= 3; i++) {
                a.current.client.onPageStarted(web, AssetPolicy.HOME, null);
                a.updateProgress(25);
                pull(a, 550, MotionEvent.ACTION_UP);
                assertEquals(i, shadowOf(web).getReloadInvocations());
                assertEquals(i, a.pages.refreshCount());
            }
            pull(a, 550, MotionEvent.ACTION_CANCEL);
            assertEquals(3, shadowOf(web).getReloadInvocations());
        }
    }

    @Test public void loadingPageCanRefreshBeforeRendererAcceptsInput() {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = activity.get();
            a.navigate(AssetPolicy.HOME);
            WebView web = a.current.web;
            // Exercise the parent's own touch path without a consuming child.
            a.pages.removeView(web);
            measure(a.pages, 900, 1800);
            pull(a, 550, MotionEvent.ACTION_UP);
            pull(a, 550, MotionEvent.ACTION_UP);
            assertEquals(2, shadowOf(web).getReloadInvocations());
        }
    }

    @Test public void pullSkipsSignInPopupsAndTabChanges() {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = activity.get();
            a.navigate(AssetPolicy.HOME);
            BrowserTab original = a.current;
            attachTouchSurface(a);
            original.client.onPageStarted(original.web, "https://connect.mobage.jp/", null);
            pull(a, 550, MotionEvent.ACTION_UP);
            original.client.onPageStarted(original.web, AssetPolicy.HOME, null);
            touch(a.pages, MotionEvent.ACTION_DOWN, 320, 120);
            touch(a.pages, MotionEvent.ACTION_MOVE, 320, 630);
            BrowserTab popup = a.newTab(original);
            touch(a.pages, MotionEvent.ACTION_UP, 320, 680);
            popup.client.onPageStarted(popup.web, AssetPolicy.HOME, null);
            measure(a.pages, 900, 1800);
            pull(a, 550, MotionEvent.ACTION_UP);
            assertEquals(0, shadowOf(popup.web).getReloadInvocations());
            assertEquals(0, shadowOf(original.web).getReloadInvocations());
        }
    }

    @Test public void bottomBarTracksFingerCancelsAndSlidesBothWays() {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            SwipeBar bar = activity.get().bar;
            measure(bar, 900, 120);
            assertEquals(View.INVISIBLE, bar.links.getVisibility());
            touch(bar, MotionEvent.ACTION_DOWN, 620, 55);
            touch(bar, MotionEvent.ACTION_MOVE, 410, 55);
            assertEquals(-210, bar.tools.getTranslationX(), .01);
            assertEquals(690, bar.links.getTranslationX(), .01);
            assertEquals(View.VISIBLE, bar.links.getVisibility());
            touch(bar, MotionEvent.ACTION_CANCEL, 410, 55);
            shadowOf(Looper.getMainLooper()).idleFor(350, java.util.concurrent.TimeUnit.MILLISECONDS);
            assertSame(bar.tools, bar.activeRow());
            assertEquals(0, bar.tools.getTranslationX(), .01);
            assertEquals(View.INVISIBLE, bar.links.getVisibility());
            touch(bar, MotionEvent.ACTION_DOWN, 600, 50);
            touch(bar, MotionEvent.ACTION_MOVE, 300, 50);
            touch(bar, MotionEvent.ACTION_UP, 250, 50);
            shadowOf(Looper.getMainLooper()).idleFor(350, java.util.concurrent.TimeUnit.MILLISECONDS);
            assertSame(bar.links, bar.activeRow());
            assertEquals(View.INVISIBLE, bar.tools.getVisibility());
            touch(bar, MotionEvent.ACTION_DOWN, 220, 50);
            touch(bar, MotionEvent.ACTION_MOVE, 420, 50);
            assertEquals(200, bar.links.getTranslationX(), .01);
            assertEquals(-700, bar.tools.getTranslationX(), .01);
            touch(bar, MotionEvent.ACTION_UP, 600, 50);
            shadowOf(Looper.getMainLooper()).idleFor(350, java.util.concurrent.TimeUnit.MILLISECONDS);
            assertSame(bar.tools, bar.activeRow());
            assertEquals(0, bar.tools.getTranslationX(), .01);
            assertEquals(View.INVISIBLE, bar.links.getVisibility());
            assertTrue(activity.get().current.start);
        }
    }

    @Test public void capacityPickerPersistsOnlyAfterApplyingAndConfirmsReduction() {
        try (ActivityController<MainActivity> activity =
                     Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a = activity.get();
            SharedPreferences prefs = a.getSharedPreferences("browser", 0);
            a.chooseCapacity();
            android.app.AlertDialog picker = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals(5, picker.getListView().getCount());
            assertEquals("1 GiB", picker.getListView().getItemAtPosition(2));
            picker.getListView().setItemChecked(2, true);
            assertFalse(prefs.contains("cacheMiB"));
            picker.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1024, prefs.getInt("cacheMiB", -1));
            a.chooseCapacity();
            picker = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals(2, picker.getListView().getCheckedItemPosition());
            picker.getListView().setItemChecked(0, true);
            picker.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1024, prefs.getInt("cacheMiB", -1));
            android.app.AlertDialog warning = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("降低上限", warning.getButton(android.app.AlertDialog.BUTTON_POSITIVE).getText());
            warning.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(256, prefs.getInt("cacheMiB", -1));
        }
    }

    @Test public void doNotStoreLoginUrls() {
        assertTrue(GameClient.isLoginSite("https://connect.mobage.jp/"));
        assertTrue(GameClient.isLoginSite("https://ssl.sp.mbga.jp/"));
        assertFalse(GameClient.isLoginSite("https://mobage.jp.evil.example/"));
        assertFalse(GameClient.isLoginSite("https://notmbga.jp/"));
        assertFalse(GameClient.isLoginSite("http://connect.mobage.jp/"));
        assertFalse(QuickLinks.valid("https://connect.mobage.jp/"));
        assertFalse(QuickLinks.valid(AssetPolicy.HOME + "?code=test#mypage"));
        assertTrue(QuickLinks.valid(QuickLinks.MOBAGE + "#quest/assist"));
    }
}
