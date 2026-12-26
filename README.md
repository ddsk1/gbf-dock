<p align="center"><img src="docs/icon.svg" alt="" width="84"></p>
<h1 align="center">GBF Dock</h1>
<p align="center">面向《碧蓝幻想》的非官方 Android 浏览器</p>
<p align="center"><a href="https://github.com/ddsk1/gbf-dock/releases/latest">下载 APK</a> · <a href="#从源码构建">从源码构建</a> · <a href="REVIEW.md">验证与排查</a> · <a href="LICENSE">Apache-2.0</a></p>

GBF Dock 使用系统 WebView 打开游戏，在手机上缓存常用素材。游戏页面只保留底部工具栏，左右滑动就能切换五个自定义快捷位置。支持 Android 8.0 及以上版本，无需 Root、VPN 或安装证书。

## 安装与登录

1. 在 [Releases](https://github.com/ddsk1/gbf-dock/releases/latest) 下载 `GBF-Dock-*.apk`。已安装同签名旧版「GBF Cache 浏览器」时可直接覆盖更新，包名仍为 `local.gbf.browser`。安装不会替换 SkyLeap。
2. 从起始页选择「GBF 官网」或「Mobage 登录」，按原账号的登录方式操作。授权窗口打开后，先在底部核对域名。完成授权后按页面提示关闭窗口，回到原标签。
3. 首次打开一个页面时，允许缓存的素材会陆续写入本机。到「菜单 → 素材缓存」查看内存命中、磁盘命中、写盘次数和磁盘用量。点「调容量」可以更改上限。

GBF Dock 与 SkyLeap 各自保存登录信息。账号能否在多个浏览器维持登录取决于平台。项目与游戏及 SkyLeap 官方无关，不提供 SkyLeap 专属积分功能。应用不附带游戏文件。

## 手势与快捷操作

| 操作 | 效果 |
| --- | --- |
| 在游戏页向下拉 | 手指不用抬起。页面滚到顶部后继续下拉，圆环变亮时松手刷新。仅滚到顶部不会刷新。页面还在加载时也可以再次下拉 |
| 在底栏左右滑动 | 工具栏和快捷栏跟随手指滑动，距离不足时回弹 |
| 长按「菜单」 | 直接切换两排按钮 |
| 长按快捷位置 | 保存当前页面、改名、换图标、调换位置或恢复默认 |
| 轻触「页面」或长按 | 管理标签页或直接新建页面 |
| 轻触「直达」或长按 | 打开或更新保存的游戏页面 |
| 菜单 → 自定义工具栏 | 调整前四个按钮，保留菜单入口 |

下拉刷新只在当前游戏主页面生效。起始页、登录子窗口及外站不启用该手势。网页内嵌滚动区域可能独立于 WebView 滚动，遇到误触可关闭手势，继续使用底栏的刷新按钮。

## 缓存与隐私

已验证的小图片可在内存中复用，单张最多 2 MiB。内存预算为应用堆上限的 1/8，最高 128 MiB。重复访问的图片优先保留。相同图片请求最多等待首个请求 1.5 秒，超时后独立读取。

切到后台会释放内存图片。同一进程回到前台时，从磁盘预热近期重复访问且仍有效的图片，最多 16 MiB。预热不会联网，进程结束后不保留热点记录。

在「菜单 → 设置 → 缓存容量」选择 **256 MiB（默认）、512 MiB、1 GiB、2 GiB 或 4 GiB**，点「应用」后立即生效。扩大上限会保留已有文件，按需占用空间。调低时需要再次确认，超出上限的部分会优先淘汰最久未使用的素材。

- 仅处理指定 HTTPS CDN 的静态 GET 子请求，包括图片、完整音频、脚本、样式和字体。默认、英文和日文后缀目录分别保存，保留版本号。容量只针对额外的 CDN 缓存，系统可能回收这些文件。
- 带版本参数或空查询串的图片，如果通过校验、有 ETag 或 Last-Modified，且服务器未指定缓存策略，默认可复用 1 小时。同一地址的内容在这段时间内更新时，可能会暂时看到旧图。版本参数变化会立即使用新的缓存条目。
- 「素材缓存」里的「磁盘命中」表示直接读取本机文件。「内存命中」和并发「合并」单独计数。「确认未变」仍需联网验证。「验证后重传」是服务器在验证后又返回完整响应的次数，已计入「网络加载」。进程重启会重置统计，保留磁盘文件。
- 游戏接口、登录、带凭据的请求和分段下载由 WebView 处理。额外缓存不转发 Cookie 或授权信息，不修改系统网络设置。项目不含分析 SDK。
- 普通图片在交付前检查长度和文件结构。遇到损坏的旧图片会尝试重新获取。单图超过 4 MiB、缓冲预算不足或响应不符合规则时交回 WebView。
- 可在设置中暂停额外缓存，或关闭游戏和 Mobage 页的跨站 Cookie。关闭跨站 Cookie 可能影响登录。清理素材缓存不清理登录数据。
- 缓存不能让游戏离线运行。详见[缓存策略与问题排查](REVIEW.md)。

## 从源码构建

使用 Windows PowerShell、JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0，确保 `curl.exe` 可用。设置 `JAVA_HOME` 和 `ANDROID_HOME` 后执行以下命令。

```powershell
git clone https://github.com/ddsk1/gbf-dock.git
Set-Location gbf-dock
.\scripts\build.ps1
.\scripts\test-ui.ps1
```

构建脚本下载并校验固定版本的依赖，运行 JVM 缓存测试，再通过 AAPT2、javac、D8、zipalign 和 apksigner 构建并验证 `build\GBF-Dock-0.3.5.apk`。界面测试使用 Robolectric，首次运行需下载测试依赖。加 `-Live` 可额外测试一张公开 CDN 图片。

首次构建会在 `.keys/` 生成本地签名密钥，密码由当前 Windows 用户的 DPAPI 保护。请妥善保存并避免提交密钥。自行构建的 APK 与发布版签名不同，无法相互覆盖升级。

## 许可与反馈

源码采用 [Apache License 2.0](LICENSE)。第三方依赖说明见 [NOTICE.txt](app/src/main/assets/NOTICE.txt)。

欢迎提交 [Issue](https://github.com/ddsk1/gbf-dock/issues)。请附应用版本、Android 与 WebView 版本、游戏语言和复现步骤。请勿上传账号、Cookie、授权回调、完整网页请求或包含个人信息的截图。
