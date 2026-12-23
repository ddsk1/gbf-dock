# GBF Dock 验证与排查

## 0.3.1 加载期间下拉刷新

移除等待页面加载完成或 12 秒超时的限制。WebView 暂未接收触摸时，手势容器也可直接跟踪下拉。保留游戏页顶部、单指方向、距离和松手判断。加载进度仅用于计数，不参与判断是否允许刷新。

新增两项回归测试。第一项在没有页面完成回调和计时器推进的情况下连续下拉三次，检查每次各调用一次刷新。第二项模拟子视图未接收触摸，检查连续两次下拉均可触发刷新。

两项回归测试在 0.3.0 的代码上均复现失败，修复后通过。0.3.1 共通过 12 项 Robolectric 测试和 113 项缓存检查，包含公开 CDN 样本。

## 0.3.0 验证记录

| 范围 | 已验证内容 |
| --- | --- |
| JVM 与公开 CDN | 113 项检查通过，包含默认和英文目录的三个公开 PNG 样本。首次下载后再次读取，命中本地且字节相同 |
| Android 模拟环境 | 10 项 Robolectric 测试通过，覆盖页面跳转、窗口回传、快捷栏、刷新与缓存请求。包含一项可选的公开 CDN 测试 |
| Android 16 真机 | 从同签名 0.2.4 覆盖更新。启动页显示 GBF Dock，检测到游戏页下拉刷新和快捷栏切换，英文素材继续命中缓存 |
| APK | 包名 `local.gbf.browser`，最低 API 26，目标 API 35。只声明 INTERNET 权限。通过 v2、v3 签名和 zipalign 检查 |

手势测试对触摸序列和控件位置做断言，未测量动画帧率。模拟环境以接收触摸事件的 View 替代 Chromium 渲染表面，滚动位置与刷新调用仍取自选中的 WebView。真机抽样不能代表所有厂商的 WebView、网络环境或登录平台。

## 在本地复测

先按 [README](README.md#从源码构建) 安装构建依赖。以下命令会访问游戏公开 CDN，不需要真实登录。

```powershell
$cdn = 'https://prd-game-a-granbluefantasy.akamaized.net'
.\scripts\build.ps1 -Live @(
    "$cdn/assets/img/sp/touch_icon.png",
    "$cdn/assets/img/sp/coopraid/common/pop_btn.png",
    "$cdn/assets_en/img/sp/coopraid/common/pop_btn.png"
)
.\scripts\test-ui.ps1 -Live
```

不传 `-Live` 时可跳过外部 CDN 样本。依赖首次下载仍需要联网。缓存测试使用临时目录和回环 HTTP 服务，测试清理操作仅针对测试目录。

### 手势检查

1. 打开游戏页并滚动到顶。轻微下拉后松手应取消，完整下拉到圆环变亮后松手应刷新一次。上一次加载尚未完成时，立即再次下拉，确认可以再次刷新。
2. 从尚未滚动到顶的位置开始下拉，检查页面正常滚动。在登录子窗口、外站或禁用下拉刷新后，不能触发手势刷新。
3. 在底栏向左或向右拖动，确认两排按钮连续移动。短拖后松手应回弹，完整横滑应切换一排。拖动期间不要触发按钮点击或长按动作。
4. 点击和长按各个快捷按钮，检查目标页面与编辑菜单。切换标签页后默认显示工具栏。

### 缓存检查

打开同一页面两次，观察「菜单 → 素材缓存」。必要时在安全页面退出应用，再重新打开。进程重启后计数归零，磁盘内容可继续复用。

| 现象 | 检查方向 |
| --- | --- |
| 磁盘变化小 | 查看「本地命中」和「确认未变」。写盘还包括替换已有文件。WebView 自身也能复用资源 |
| 素材请求为零 | 检查缓存开关、当前页面和语言目录。只统计 `/assets/`、`/assets_en/` 与 `/assets_jp/` 开头的 GET 子请求 |
| 素材被跳过 | 域名、路径、来源、凭据、条件请求或 Range 不满足规则时由 WebView 自行处理 |
| 缺图 | 观察图片损坏、读写失败、响应不符、WebView 和 HTTP 错误。可在设置中暂停额外缓存并在安全页面刷新对比，保留原有缓存 |
| 登录停在新窗口 | 使用「菜单 → 登录窗口自检」。该测试只验证窗口通信，不验证平台账号或授权状态 |

## 实现边界

- [AssetPolicy](app/src/main/java/local/gbf/browser/AssetPolicy.java) 限制资源域名、路径、请求类型和响应类型。不同语言或查询版本分别缓存，不跨语言替换同名文件。
- [AssetCache](app/src/main/java/local/gbf/browser/AssetCache.java) 使用 256 MiB 的 OkHttp 磁盘缓存。图片检查包含长度与格式特征，不包含完整解码及 GPU 渲染。单图检查上限为 4 MiB，缓冲预算为 16 MiB。非图片流若中途断网可能仍需刷新。
- [PullRefreshLayout](app/src/main/java/local/gbf/browser/PullRefreshLayout.java) 只在手势从游戏主页面顶部开始时拦截下拉。网页内部滚动区域与 WebView 的滚动状态可能不同。
- [SwipeBar](app/src/main/java/local/gbf/browser/SwipeBar.java) 使用两个原生按钮行和位移动画，静止时隐藏非活动按钮行。
