package local.gbf.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.CookieManager;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final ExecutorService STORAGE = Executors.newSingleThreadExecutor();
    private static AssetCache cache;
    private SharedPreferences prefs;
    private static final int INK = 0xffe5edf8, AQUA = 0xff77dbd4, MUTED = 0xffadc1db;
    private static final int MAX_TABS = 8;
    final ArrayList<BrowserTab> tabs = new ArrayList<>();
    BrowserTab current;
    private TextView host, closePopup;
    LinearLayout originRow;
    private ProgressBar progress;
    PullRefreshLayout pages;
    private ScrollView dashboard;
    SwipeBar bar;
    QuickLinks links;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("browser", MODE_PRIVATE);
        if (cache == null) cache = new AssetCache(new File(getCacheDir(), "cdn-v1"),
                AssetCache.Capacity.fromMiB(prefs.getInt("cacheMiB", 256)));
        links = new QuickLinks(this, prefs);
        buildScreen();
        newTab(null);
        // Only restore ordinary game routes. Never persist an authentication URL or a popup.
        if (state != null) {
            String url = state.getString("route", "");
            if (QuickLinks.valid(url) || AssetPolicy.HOME.equals(url) || QuickLinks.MOBAGE.equals(url))
                navigate(url);
        }
    }

    @SuppressWarnings("deprecation")
    private void buildScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xff101d30);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets p = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(p.left, p.top, p.right, p.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        pages = new PullRefreshLayout(this, () ->
                current != null && !current.start && current.opener == null && current.client.onGamePage()
                        && prefs.getBoolean("pullRefresh", true)
                        ? current.web : null);
        root.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1));
        dashboard = dashboard();
        pages.addView(dashboard, -1, -1);

        // Never reserve space at the top. Keep the origin visible on sign-in and external pages.
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        pages.addView(progress, new FrameLayout.LayoutParams(-1, dp(2), Gravity.BOTTOM));
        originRow = new LinearLayout(this);
        originRow.setGravity(Gravity.CENTER_VERTICAL);
        originRow.setBackgroundColor(0xff182f4b);
        originRow.setVisibility(View.GONE);
        host = text("", 13, INK);
        host.setSingleLine();
        host.setPadding(dp(12), 0, dp(12), 0);
        host.setEllipsize(TextUtils.TruncateAt.START);
        host.setGravity(Gravity.CENTER);
        originRow.addView(host, new LinearLayout.LayoutParams(0, -1, 1));
        closePopup = text("关闭窗口", 13, AQUA);
        closePopup.setGravity(Gravity.CENTER);
        closePopup.setOnClickListener(v -> {
            if (current.opener != null) closeTab(current);
        });
        originRow.addView(closePopup, dp(84), -1);
        root.addView(originRow, -1, -2);
        bar = new SwipeBar(this);
        root.addView(bar, -1, dp(56));
        setContentView(root);
    }

    private TextView text(String value, int sp, int color) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(sp);
        label.setTextColor(color);
        label.setGravity(Gravity.CENTER_VERTICAL);
        return label;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setCornerRadius(dp(radius));
        drawable.setColor(color);
        return drawable;
    }

    private ScrollView dashboard() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xff182f4b, 0xff0b1829, 0xff0b1829}));
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(26), dp(20), dp(20));
        scroll.addView(panel);
        TextView logo = text(getString(R.string.app_name), 28, INK);
        logo.setTypeface(Typeface.DEFAULT_BOLD);
        logo.setCompoundDrawablesWithIntrinsicBounds(R.drawable.launcher, 0, 0, 0);
        logo.getCompoundDrawables()[0].setBounds(0,0,dp(46),dp(46));
        logo.setCompoundDrawables(logo.getCompoundDrawables()[0], null, null, null);
        logo.setCompoundDrawablePadding(dp(10));
        panel.addView(logo, -1, dp(54));
        panel.addView(text("选择原账号使用的入口", 14, MUTED), -1, dp(52));
        card(panel, "Mobage 登录", "gbf.game.mbga.jp", 0xff77dbd4, 0xff0c2533,
                v -> navigate(QuickLinks.MOBAGE));
        card(panel, "GBF 官网", "game.granbluefantasy.jp", 0xff244260, INK,
                v -> navigate(AssetPolicy.HOME));
        TextView note = text("已有账号请使用原登录平台。登录窗口关闭后会回到发起登录的页面。", 13, MUTED);
        note.setLineSpacing(dp(3), 1);
        note.setPadding(0, dp(4), 0, dp(18));
        panel.addView(note);
        card(panel, "我的快捷栏", "横滑底栏切换 · 长按编辑五个位置", 0xff162c44, INK,
                v -> toggleBar());
        card(panel, "素材缓存", "查看命中统计、清理与登录设置", 0xff162c44, INK,
                v -> showStats());
        return scroll;
    }

    private void card(LinearLayout parent, String title, String sub, int background, int color,
                      View.OnClickListener action) {
        LinearLayout row = new LinearLayout(this);
        row.setPadding(dp(16), dp(13), dp(14), dp(13));
        row.setBackground(shape(background, 16));
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout copy = new LinearLayout(this);
        copy.setOrientation(LinearLayout.VERTICAL);
        TextView label = text(title, 17, color);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        copy.addView(label);
        TextView hint = text(sub, 12, color);
        hint.setPadding(0, dp(4), 0, 0);
        hint.setAlpha(.84f);
        copy.addView(hint);
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(text("›", 26, color));
        row.setOnClickListener(action);
        row.setFocusable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        parent.addView(row, lp);
    }

    boolean loginCookies() { return prefs.getBoolean("thirdParty", true); }
    private boolean caching() { return prefs.getBoolean("cache", true); }

    void prepareCookies(WebView web, String url) {
        if (web != null) CookieManager.getInstance().setAcceptThirdPartyCookies(web,
                loginCookies() && GameClient.isLoginSite(url));
    }

    BrowserTab newTab(BrowserTab opener) {
        if ((tabs.size() >= MAX_TABS && opener == null) || tabs.size() >= MAX_TABS + 2) {
            hint("请先关闭一个页面");
            return null;
        }
        BrowserTab tab = new BrowserTab(this, opener, cache, caching());
        tabs.add(tab);
        pages.addView(tab.web, 0, new FrameLayout.LayoutParams(-1, -1));
        select(tab);
        return tab;
    }

    void select(BrowserTab tab) {
        if (!tabs.contains(tab)) return;
        pages.reset();
        current = tab;
        // Keep the opener alive to receive the provider's postMessage and close events.
        for (BrowserTab page : tabs)
            page.web.setVisibility(page == tab && !page.start ? View.VISIBLE : View.GONE);
        dashboard.setVisibility(tab.start ? View.VISIBLE : View.GONE);
        if (!tab.start) tab.web.requestFocus();
        updateProgress(tab.start ? 100 : tab.web.getProgress());
        bar.showTools();
        renderBar();
    }

    void closeTab(BrowserTab tab) {
        int index = tabs.indexOf(tab);
        if (index < 0) return;
        for (BrowserTab child : tabs) {
            if (child.opener == tab) {
                hint("请先关闭此页打开的子窗口");
                return;
            }
        }
        tabs.remove(index);
        pages.removeView(tab.web);
        // Defer destruction until the WebChromeClient callback has returned.
        pages.post(tab.web::destroy);
        if (tabs.isEmpty()) newTab(null);
        else if (tab == current) select(tabs.contains(tab.opener) ? tab.opener
                : tabs.get(Math.min(index, tabs.size()-1)));
        else renderBar();
    }

    void showAddress(WebView web, String url) {
        for (BrowserTab tab : tabs) if (tab.web == web) {
            tab.address = url == null ? "" : url;
            tab.updateCookies();
            if (tab == current) renderOrigin();
            return;
        }
    }

    private String pageName(BrowserTab tab) {
        if (tab.start) return "起始页";
        String hostname = Uri.parse(tab.address).getHost();
        if (hostname == null) return tab.opener == null ? "正在打开" : "新窗口";
        return hostname;
    }

    void updateProgress(int value) {
        progress.setProgress(value);
        progress.setAlpha(value >= 100 || value <= 0 ? 0f : 1f);
    }

    private void renderOrigin() {
        boolean child = current.opener != null;
        boolean show = !current.start && (child || !AssetPolicy.gamePage(current.address));
        originRow.setVisibility(show ? View.VISIBLE : View.GONE);
        closePopup.setVisibility(child ? View.VISIBLE : View.GONE);
        originRow.setMinimumHeight(dp(child ? 44 : 28));
        host.setText(show ? pageName(current) : "");
    }

    String currentUrl() { return current.start ? null : current.web.getUrl(); }

    String gameBase() {
        String url = currentUrl();
        if (url != null && url.startsWith(QuickLinks.MOBAGE)) return QuickLinks.MOBAGE;
        if (url != null && url.startsWith(AssetPolicy.HOME)) return AssetPolicy.HOME;
        return prefs.getBoolean("mobage", false) ? QuickLinks.MOBAGE : AssetPolicy.HOME;
    }

    void navigate(String url) {
        if (!(AssetPolicy.HOME.equals(url) || QuickLinks.MOBAGE.equals(url) || QuickLinks.valid(url)))
            return;
        if (current.opener != null) {
            hint("请先完成登录或关闭子窗口");
            return;
        }
        if (QuickLinks.MOBAGE.equals(url) || AssetPolicy.HOME.equals(url))
            prefs.edit().putBoolean("mobage", url.equals(QuickLinks.MOBAGE)).apply();
        current.start = false;
        dashboard.setVisibility(View.GONE);
        current.web.setVisibility(View.VISIBLE);
        current.client.syncPage(url);
        showAddress(current.web, url);
        current.web.loadUrl(url);
    }

    private void startPage() {
        if (current.start) return;
        for (BrowserTab tab : tabs) {
            if (tab.start) { select(tab); return; }
        }
        newTab(null);
    }

    void hint(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    void toggleBar() {
        bar.toggle();
    }

    private static final int[] ICONS = {R.drawable.back, R.drawable.refresh, R.drawable.rocket,
            R.drawable.tabs, R.drawable.home, R.drawable.grid, R.drawable.cache, R.drawable.add};
    private static final String[] ACTIONS = {"返回", "刷新", "直达", "页面", "主页", "快捷栏", "缓存", "新页面"};

    void renderBar() {
        renderOrigin();
        bar.links.removeAllViews();
        bar.tools.removeAllViews();
        for (int i = 0; i < QuickLinks.COUNT; i++) {
            final int slot = i;
            button(bar.links, links.label(i), links.icon(i), true, v -> links.open(slot))
                    .setOnLongClickListener(v -> { links.edit(slot); return true; });
        }
        for (int i = 0; i < 4; i++) {
            final int slot = i;
            int action = prefs.getInt("tool" + i, i);
            String label = action == 3 ? "页面 " + tabs.size() : ACTIONS[action];
            button(bar.tools, label, ICONS[action], action == 2, v -> runTool(action))
                    .setOnLongClickListener(v -> {
                        if (action == 2) saveQuick();
                        else if (action == 3) newTab(null);
                        else customize(slot);
                        return true;
                    });
        }
        button(bar.tools, "菜单", R.drawable.menu, false, v -> menu())
                .setOnLongClickListener(v -> { toggleBar(); return true; });
    }

    private TextView button(LinearLayout row, String title, int icon, boolean highlight, View.OnClickListener click) {
        int color = highlight ? AQUA : INK;
        TextView button = text(title, 11, color);
        button.setGravity(Gravity.CENTER);
        button.setSingleLine();
        button.setEllipsize(TextUtils.TruncateAt.END);
        android.graphics.drawable.Drawable image = getDrawable(icon).mutate();
        image.setTint(color);
        button.setCompoundDrawablesWithIntrinsicBounds(null, image, null, null);
        button.setCompoundDrawablePadding(dp(3));
        TypedValue background = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, background, true);
        if (background.resourceId != 0) button.setBackgroundResource(background.resourceId);
        button.setFocusable(true);
        button.setOnClickListener(click);
        row.addView(button, new LinearLayout.LayoutParams(0, -1, 1));
        return button;
    }

    private void runTool(int action) {
        switch (action) {
            case 0: back(); break;
            case 1: if (current.start) dashboard.smoothScrollTo(0, 0); else current.web.reload(); break;
            case 2:
                String url = prefs.getString("shortcut", "");
                if (QuickLinks.valid(url)) navigate(url);
                else saveQuick();
                break;
            case 3: tabList(); break;
            case 4: navigate(gameBase() + "#mypage"); break;
            case 5: toggleBar(); break;
            case 6: showStats(); break;
            case 7: newTab(null); break;
        }
    }

    private void saveQuick() {
        String url = currentUrl();
        boolean canSave = QuickLinks.valid(url);
        String saved = prefs.getString("shortcut", "");
        String info = QuickLinks.valid(saved) ? "已保存  #" + Uri.parse(saved).getFragment() : "未设置直达页";
        info += canSave ? "\n当前页  #" + Uri.parse(url).getFragment() : "\n先进入游戏内的目标页，再长按「直达」保存。";
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle("一键直达").setMessage(info).setNegativeButton("关闭", null);
        if (canSave) dialog.setPositiveButton("保存当前页", (d, w) -> {
            prefs.edit().putString("shortcut", url).apply();
            hint("已保存直达页");
        });
        if (QuickLinks.valid(saved)) dialog.setNeutralButton("移除", (d, w) ->
                prefs.edit().remove("shortcut").apply());
        dialog.show();
    }

    private void customize(int slot) {
        if (slot < 0) {
            String[] items = new String[4];
            for (int i=0; i<4; i++) items[i] = (i+1) + "    " + ACTIONS[prefs.getInt("tool"+i, i)];
            new AlertDialog.Builder(this).setTitle("选择要更换的位置")
                    .setItems(items, (d, i) -> customize(i))
                    .setNeutralButton("恢复默认", (d, w) -> {
                        prefs.edit().remove("tool0").remove("tool1").remove("tool2").remove("tool3").apply();
                        renderBar();
                    }).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle("工具栏位置 " + (slot + 1))
                .setItems(ACTIONS, (d, action) -> {
                    SharedPreferences.Editor editor = prefs.edit();
                    for (int i=0; i<4; i++) if (prefs.getInt("tool"+i, i) == action)
                        editor.putInt("tool"+i, prefs.getInt("tool"+slot, slot));
                    editor.putInt("tool"+slot, action).apply();
                    renderBar();
                }).show();
    }

    private void menu() {
        new AlertDialog.Builder(this).setTitle("浏览器菜单")
                .setItems(new String[]{"打开起始页", "游戏主页", "页面列表", "切换快捷栏",
                        "保存为直达页", "自定义工具栏", "素材缓存", "设置", "登录窗口自检"},
                        (d, i) -> {
                            switch (i) {
                                case 0: startPage(); break;
                                case 1: runTool(4); break;
                                case 2: tabList(); break;
                                case 3: toggleBar(); break;
                                case 4: saveQuick(); break;
                                case 5: customize(-1); break;
                                case 6: showStats(); break;
                                case 7: settings(); break;
                                case 8:
                                    BrowserTab test = newTab(null);
                                    if (test != null) {
                                        test.start = false;
                                        test.client.diagnostic = true;
                                        select(test);
                                        test.web.loadUrl(GameClient.CHECK);
                                    }
                                    break;
                            }
                        }).setNegativeButton("取消", null).show();
    }

    private void tabList() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("页面  " + tabs.size())
                .setView(scroll).setPositiveButton("＋ 新页面", (d, i) -> newTab(null))
                .setNegativeButton("取消", null).create();
        for (BrowserTab tab : tabs) {
            LinearLayout row = new LinearLayout(this);
            String title = pageName(tab);
            if (!tab.start && QuickLinks.valid(tab.web.getUrl()))
                title += "\n#" + Uri.parse(tab.web.getUrl()).getFragment();
            TextView name = text((tab == current ? "●  " : "") + title, 14, tab == current ? AQUA : INK);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setPadding(dp(20), 0, dp(4), 0);
            name.setOnClickListener(v -> { dialog.dismiss(); select(tab); });
            row.addView(name, new LinearLayout.LayoutParams(0, -1, 1));
            TextView close = text("×", 24, MUTED);
            close.setGravity(Gravity.CENTER);
            close.setContentDescription("关闭页面 " + (tabs.indexOf(tab) + 1));
            close.setOnClickListener(v -> { dialog.dismiss(); closeTab(tab); });
            row.addView(close, dp(54), -1);
            list.addView(row, -1, dp(60));
        }
        dialog.show();
    }

    // ADB diagnostic snapshot. Emit aggregate counters only, including on a locked screen.
    @Override public void dump(String prefix, java.io.FileDescriptor fd, java.io.PrintWriter out,
                               String[] args) {
        if (cache != null && current != null) {
            StringBuilder counts = new StringBuilder();
            for (AssetPolicy.Skip s : AssetPolicy.Skip.values())
                counts.append(' ').append(s.name()).append('=').append(cache.count(s));
            out.println(prefix + "GBFCache enabled=" + caching() + " game=" + current.client.onGamePage()
                    + " pulls=" + pages.refreshCount() + " midLoad=" + pages.refreshesDuringLoad()
                    + " afterScroll=" + pages.refreshesAfterScroll() + " scrollY=" + current.web.getScrollY()
                    + " cacheMiB=" + cache.capacity().mib
                    + " shortcuts=" + (bar.activeRow() == bar.links)
                    + " requests=" + cache.subresources + " assets=" + cache.assets
                    + " en=" + cache.english + " jp=" + cache.japanese + " otherCdn=" + cache.otherCdn
                    + " ram=" + cache.images.hits + " merged=" + cache.images.joined + " warmed=" + cache.images.warmed
                    + " local=" + cache.local + " validated=" + cache.revalidated
                    + " network=" + cache.network + " reload=" + cache.refresh
                    + " writes=" + cache.disk.writeSuccessCount() + " aborts=" + cache.disk.writeAbortCount()
                    + " fallback=" + cache.fallback + " io=" + cache.io + " damaged=" + cache.invalid
                    + " rejected=" + cache.rejected + " limit=" + cache.bypass
                    + " webError=" + cache.webError + " webHttp=" + cache.webHttp + counts
                    + " conditional200=" + cache.conditional + " sameTag=" + cache.sameTag
                    + " query200=" + cache.queryDownloads + " defaultLifetime=" + cache.defaultLifetime
                    + " localSumMs=" + cache.localNs.get() / 1000000
                    + " remoteSumMs=" + cache.remoteNs.get() / 1000000
                    + current.client.timing());
        }
        super.dump(prefix, fd, out, args);
    }

    private void showStats() {
        STORAGE.execute(() -> {
            String size;
            try {
                long used = cache.disk.size();
                AssetCache.Capacity cap = cache.capacity();
                size = String.format(Locale.ROOT, "%.2f MiB / %s  (%.1f%%)",
                        used / (double) AssetCache.MIB, cap.label(), 100.0 * used / cap.bytes());
            } catch (IOException e) { size = "暂时无法读取"; }
            String info = "磁盘用量    " + size
                    + "\n\n本次运行 · 素材请求 " + cache.assets
                    + "\n其中 assets_en " + cache.english + "　assets_jp " + cache.japanese
                    + "\n写盘成功 " + cache.disk.writeSuccessCount() + "　中止 " + cache.disk.writeAbortCount()
                    + "\n内存命中 " + cache.images.hits + "　合并 " + cache.images.joined + "　预热 " + cache.images.warmed
                    + "\n内存 " + cache.images.bytes()/1048576 + " / " + cache.images.budget/1048576 + " MiB"
                    + "\n磁盘命中 " + cache.local + "　确认未变 " + cache.revalidated
                    + "\n网络加载 " + cache.network + "　回退 " + cache.fallback
                    + "\n其中验证后重传 " + cache.conditional + "　ETag 未变 " + cache.sameTag
                    + "\n\n跳过原因"
                    + "\n非游戏页 " + cache.count(AssetPolicy.Skip.PAGE) + "　域名 " + cache.count(AssetPolicy.Skip.HOST)
                    + "\n路径或版本 " + cache.count(AssetPolicy.Skip.PATH) + "　来源 " + cache.count(AssetPolicy.Skip.SOURCE)
                    + "\n凭据 " + cache.count(AssetPolicy.Skip.HEADERS) + "　缓存策略 " + cache.count(AssetPolicy.Skip.CACHE_POLICY)
                    + "\n分段 " + cache.count(AssetPolicy.Skip.RANGE) + "　条件请求 " + cache.count(AssetPolicy.Skip.CONDITIONAL)
                    + "\n\n异常与限制"
                    + "\n读写失败 " + cache.io + "　图片损坏 " + cache.invalid
                    + "\n响应不符 " + cache.rejected + "　超限等 " + cache.bypass
                    + "\nWebView 错误 " + cache.webError + "　HTTP 错误 " + cache.webHttp
                    + "\n\n写盘包含更新旧文件。WebView 自身的缓存不计入磁盘用量。";
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                new AlertDialog.Builder(this)
                        .setTitle(caching() ? "素材缓存已开启" : "素材缓存已暂停")
                        .setMessage(info)
                        .setNeutralButton("调容量", (d, w) -> chooseCapacity())
                        .setNegativeButton("清理", (d, w) -> confirmClear())
                        .setPositiveButton("完成", null).show();
            });
        });
    }

    void chooseCapacity() {
        AssetCache.Capacity[] choices = AssetCache.Capacity.values();
        String[] labels = new String[choices.length];
        for (int i = 0; i < labels.length; i++) labels[i] = choices[i].label();
        new AlertDialog.Builder(this).setTitle("素材缓存上限")
                .setSingleChoiceItems(labels, cache.capacity().ordinal(), null)
                .setNegativeButton("取消", null)
                .setPositiveButton("应用", (dialog, which) -> {
                    int index = ((AlertDialog) dialog).getListView().getCheckedItemPosition();
                    if (index < 0 || index >= choices.length) return;
                    AssetCache.Capacity next = choices[index];
                    if (next.mib < cache.capacity().mib) {
                        new AlertDialog.Builder(this).setTitle("降低上限到 " + next.label() + "？")
                                .setMessage("如果用量超过新上限，会优先移除最久未使用的素材。登录数据和快捷页会保留。")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("降低上限", (d, w) -> setCapacity(next)).show();
                    } else setCapacity(next);
                }).show();
    }

    private void setCapacity(AssetCache.Capacity next) {
        cache.resize(next);
        prefs.edit().putInt("cacheMiB", next.mib).apply();
        showStats();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this).setTitle("清理素材缓存？")
                .setMessage("仅清理本应用的 CDN 文件，保留登录状态和快捷页。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清理", (d, w) -> STORAGE.execute(() -> {
                    try {
                        cache.clear();
                        runOnUiThread(() -> hint("已清理素材缓存"));
                    } catch (IOException e) {
                        runOnUiThread(() -> hint("清理失败，请稍后重试"));
                    }
                })).show();
    }

    private void settings() {
        boolean cookies = loginCookies();
        new AlertDialog.Builder(this).setTitle("浏览器设置")
                .setMultiChoiceItems(new String[]{"启用额外的 CDN 缓存", "游戏与 Mobage 页允许跨站 Cookie",
                                "游戏页下拉刷新"},
                        new boolean[]{caching(), cookies, prefs.getBoolean("pullRefresh", true)}, (dialog, i, value) -> {
                            if (i == 0) {
                                prefs.edit().putBoolean("cache", value).apply();
                                for (BrowserTab tab : tabs) tab.client.enabled = value;
                                cache.images.reset(!value,true);
                            } else if (i == 1) {
                                prefs.edit().putBoolean("thirdParty", value).apply();
                                for (BrowserTab tab : tabs) tab.updateCookies();
                            } else {
                                prefs.edit().putBoolean("pullRefresh", value).apply();
                            }
                        })
                .setNegativeButton("缓存容量", (d, w) -> chooseCapacity())
                .setNeutralButton("关于", (d, w) -> new AlertDialog.Builder(this)
                        .setTitle(getString(R.string.app_name) + "  0.3.5")
                        .setMessage("非官方浏览器，独立登录。不会读取 SkyLeap 的数据。"
                            + "\n\n游戏页到顶后下拉，圆环变亮时松手刷新。左右滑动底栏可切换五个快捷位置，长按可自定义。"
                            + "\n\n本应用采用 OkHttp、Okio 和 Kotlin 标准库。许可见 APK 内 assets 目录。")
                        .setPositiveButton("知道了", null).show())
                .setPositiveButton("完成", null).show();
    }

    private void back() {
        if (current.opener != null) closeTab(current);
        else if (!current.start && current.web.canGoBack()) current.web.goBack();
        else if (tabs.size() > 1) closeTab(current);
        else if (!current.start) {
            current.start = true;
            select(current);
        } else moveTaskToBack(true);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { back(); }

    @Override protected void onSaveInstanceState(Bundle state) {
        String url = currentUrl();
        if (QuickLinks.valid(url) || AssetPolicy.HOME.equals(url) || QuickLinks.MOBAGE.equals(url))
            state.putString("route", url);
        super.onSaveInstanceState(state);
    }

    @Override protected void onPause() {
        for (BrowserTab tab : tabs) tab.web.onPause();
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        for (BrowserTab tab : tabs) tab.web.onResume();
    }

    @Override protected void onStart() {
        super.onStart();
        if (caching()) STORAGE.execute(cache.images.resume(cache));
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level == TRIM_MEMORY_UI_HIDDEN) cache.images.reset(true,false);
        else if (level >= TRIM_MEMORY_RUNNING_LOW) cache.images.clear();
    }

    @Override protected void onStop() {
        cache.images.reset(true,false);
        super.onStop();
        STORAGE.execute(() -> CookieManager.getInstance().flush());
    }

    @Override protected void onDestroy() {
        pages.removeAllViews();
        for (BrowserTab tab : tabs) tab.web.destroy();
        tabs.clear();
        super.onDestroy();
    }
}
