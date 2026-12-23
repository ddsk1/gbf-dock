package local.gbf.browser;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.InputFilter;
import android.widget.EditText;

/** Shortcut slots contain game routes only. Authentication URLs must never be persisted. */
final class QuickLinks {
    static final String MOBAGE = "https://gbf.game.mbga.jp/";
    static final int COUNT = 5;
    private static final String[] NAMES = {"主页", "任务", "救援", "编成", "添加"};
    private static final String[] ROUTES = {"#mypage", "#quest", "#quest/assist",
            "#party/index/0/npc/0", ""};
    private static final int[] ICONS = {R.drawable.home, R.drawable.quest, R.drawable.assist,
            R.drawable.party, R.drawable.add, R.drawable.star, R.drawable.bookmark, R.drawable.rocket};
    private static final String[] SYMBOLS = {"主页", "任务", "救援", "编成", "加号", "星标", "书签", "火箭"};
    private final SharedPreferences prefs;
    private final MainActivity activity;

    QuickLinks(MainActivity activity, SharedPreferences prefs) {
        this.activity = activity;
        this.prefs = prefs;
        String old = prefs.getString("shortcut", "");
        if (!prefs.contains("link4") && valid(old)) {
            prefs.edit().putString("link4", old).putString("label4", "快捷页")
                    .putInt("icon4", 6).apply();
        }
    }

    static boolean valid(String url) {
        return url != null && url.matches(
                "https://(?:game\\.granbluefantasy\\.jp|gbf\\.game\\.mbga\\.jp)/#[A-Za-z0-9_/-]{1,200}");
    }

    String label(int slot) { return prefs.getString("label" + slot, NAMES[slot]); }
    int icon(int slot) { return ICONS[prefs.getInt("icon" + slot, slot)]; }

    String url(int slot) {
        String base = activity.gameBase();
        return prefs.getString("link" + slot, ROUTES[slot].isEmpty() ? "" : base + ROUTES[slot]);
    }

    void open(int slot) {
        String target = url(slot);
        if (valid(target)) activity.navigate(target);
        else edit(slot);
    }

    void edit(int slot) {
        String current = activity.currentUrl();
        String existing = url(slot);
        String[] options = {"保存当前游戏页", "修改名称", "更换图标", "与其他位置交换", "清空此格", "恢复默认"};
        new AlertDialog.Builder(activity).setTitle("快捷 " + (slot + 1) + " · " + label(slot))
                .setItems(options, (dialog, item) -> {
                    switch (item) {
                        case 0:
                            if (!valid(current)) activity.hint("请先打开游戏内的目标页面，再长按快捷按钮");
                            else rename(slot, current, true);
                            break;
                        case 1:
                            if (!valid(existing)) activity.hint("请先保存游戏页");
                            else rename(slot, existing, false);
                            break;
                        case 2:
                            new AlertDialog.Builder(activity).setTitle("选择图标").setItems(SYMBOLS,
                                    (d, index) -> {
                                        prefs.edit().putInt("icon" + slot, index).apply();
                                        activity.renderBar();
                                    }).show();
                            break;
                        case 3:
                            String[] titles = new String[COUNT];
                            for (int i=0; i<COUNT; i++) titles[i] = (i+1) + "  " + label(i);
                            new AlertDialog.Builder(activity).setTitle("交换位置").setItems(titles,
                                    (d, index) -> swap(slot, index)).show();
                            break;
                        case 4:
                            prefs.edit().putString("link" + slot, "").putString("label" + slot, "添加")
                                    .putInt("icon" + slot, 4).apply();
                            activity.renderBar();
                            break;
                        case 5:
                            prefs.edit().remove("label" + slot).remove("icon" + slot)
                                    .remove("link" + slot).apply();
                            activity.renderBar();
                            break;
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void rename(int slot, String url, boolean save) {
        EditText text = new EditText(activity);
        text.setSingleLine();
        text.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        text.setText(save ? "快捷" + (slot + 1) : label(slot));
        text.selectAll();
        new AlertDialog.Builder(activity).setTitle("快捷名称")
                .setMessage("#" + Uri.parse(url).getFragment()).setView(text)
                .setPositiveButton("保存", (d, w) -> {
                    String label = text.getText().toString().trim();
                    SharedPreferences.Editor editor = prefs.edit().putString("label" + slot,
                            label.isEmpty() ? "快捷" + (slot + 1) : label);
                    if (save) {
                        editor.putString("link" + slot, url);
                        if (icon(slot) == R.drawable.add) editor.putInt("icon" + slot, 5);
                    }
                    editor.apply();
                    activity.renderBar();
                }).setNegativeButton("取消", null).show();
    }

    void swap(int a, int b) {
        if (a == b) return;
        prefs.edit().putString("label" + a, label(b)).putString("label" + b, label(a))
                .putString("link" + a, url(b)).putString("link" + b, url(a))
                .putInt("icon" + a, prefs.getInt("icon" + b, b))
                .putInt("icon" + b, prefs.getInt("icon" + a, a)).apply();
        activity.renderBar();
    }
}
