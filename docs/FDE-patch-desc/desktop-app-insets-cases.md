# Desktop 窗口顶部 insets：应用 case 清单与分类

> 状态：兼容逻辑已全部回退（`7a56775b1dae`），只保留诊断日志（`0d857ef7fe5d`）。
> 本文件用于在重新设计逻辑前，把所有已知应用的表现、原因、配置方式记录完整。

## 0. 基线事实（回退后的行为，也是这轮采数据的基线）

| 事实 | 说明 |
|---|---|
| Shell 发布 `captionBar` inset | 每个 decorated desktop 窗口一个，高度 `desktop_view_default_large_header_height` = 48dp = 48px，带 `FLAG_FORCE_CONSUMING` + `FLAG_FORCE_CONSUMING_OPAQUE_CAPTION_BAR` |
| `InsetsPolicy` 对 floating 窗口 | 只保留 caption、IME 等，`statusBars`/`navigationBars` 被清零 |
| `DecorView` 消费 `statusBars` 的条件 | `decorFitsSystemWindows && !LAYOUT_IN_SCREEN && !LAYOUT_INSET_DECOR && mForceWindowDrawsBarBackgrounds && mLastTopInset != 0`（或 force-consuming + hideStatusBar） |
| `DecorView` 消费 `captionBar` 的条件 | `forceConsuming(captionBar) && hideCaptionBar`，或 `forceConsumingOpaqueCaption && 不透明 caption` |
| 结果 | **caption inset 对应用可见**（未做任何隐藏）。应用自己按 insets/资源留白的就是 48；不处理的，内容就在 0（被标题栏盖住） |

`mLastTopInset` 来自 `min(getInsets(systemBars|cutout), getInsetsIgnoringVisibility(systemBars)).top`，
floating 窗口里 `statusBars` 被清零 → 它 = 0 → 上面第一个条件不成立 → **框架默认不给内容留白**。

## 1. 分类

| 类 | 名称 | 判定依据 | 典型应用 |
|---|---|---|---|
| A | 资源自留白 | 读 `status_bar_height*` 资源并自己加 padding/占位 | 京东、应用宝、小红书首页、腾讯新闻 |
| B | inset 自留白 | 读 `statusBars/systemBars/captionBar`，自己加 padding | bilibili |
| C | listener 旁路 | 在 decor 上装 `OnApplyWindowInsetsListener`，并顶掉默认消费 | 腾讯视频播放页（横屏） |
| D | 嵌套 DecorView | 应用自己又 new 了一个 `DecorView` 放进自己的层级 | 微博 |
| E | 硬编码/布局常量 | 顶部留白写死（dp 值 / 代码常量 / 固定高度），不读任何 insets | 安居客 44、贝壳 44、QQ 31、小红书搜索页 40dp |
| F | 依赖窗口位置 | 既不读 insets 也不读资源，假定"窗口本身在状态栏下方" | 豆瓣 |
| G | 容器丢弃 margin | 把 content root 塞进不认 `MarginLayoutParams` 的容器（swipe-back 类） | 京东/应用宝（早期观察） |
| H | 全屏窗口 | 没有 caption，走 AOSP 状态栏逻辑 | 腾讯视频全屏、bilibili 全屏 |

## 2. 已知 case 明细

> "表现"= 在 FDE 桌面基线下的现象；"证据"= 实测/解包得到的数字。

### A 类：资源自留白

| 应用 | 页面/窗口 | 表现 | 证据 | 备注 |
|---|---|---|---|---|
| 京东 `com.jingdong.app.mall` | `MainFrameActivity` 首页 | 标题栏下多一条 **30px** 白条 | 运行时自带 `View 0..30` 占位；dex 里 `status_bar_height` ×11 | 我们的 fix 里它的内容根是 `LinearLayout MARG(top=48)` |
| 应用宝 `com.tencent.android.qqdownloader` | 首页 | 同上 30px | `status_bar_height` ×10 | 与京东同结构 |
| 小红书 `com.xingin.xhs` | 首页 | 30px | `status_bar_height` ×11 | — |
| 腾讯新闻 `com.tencent.news` | 首页（`SplashActivity` 容器） | 标题栏下一条 **30px 灰渐变带**；当 `status_bar_height` 为 0 时会切到另一套 header（`MARG(top=175)`、nav 背景 301） | `SkinNavBgView 48..156`、搜索行 `LinearLayout MARG(top=30)`；`mode=1` 时读到 30 会缓存 | 见 E 类里的"175 分支"说明 |

### B 类：inset 自留白

| 应用 | 页面 | 表现 | 证据 | 备注 |
|---|---|---|---|---|
| bilibili `tv.danmaku.bili` | 首页 / 搜索页 | 标题栏下 **48px** 空带（应用按 caption inset 又留了一次） | `CaptionHide: VRI[BiliMainSearchActivity]`；dex `getInsetsIgnoringVisibility` ×2、`getRootWindowInsets` ×10 | 若把 caption 对应用隐藏，它就不留 → 正常 |

### C 类：listener 旁路

| 应用 | 页面 | 表现 | 证据 | 备注 |
|---|---|---|---|---|
| 腾讯视频 `com.tencent.qqlive` | 播放页 → 点横屏 | 内容**钻进标题栏**（自己的 `onApplyWindowInsets` 丢弃了 insets，框架的 caption 消费也被跳过） | `dispatch=...` 日志里 listener 命中；修复方式为"再跑一次 `updateColorViews`" | dex 有多处 `setOnApplyWindowInsetsListener` |

### D 类：嵌套 DecorView

| 应用 | 页面 | 表现 | 证据 | 备注 |
|---|---|---|---|---|
| 微博 `com.sina.weibo` | 首页/发现/正文 | 标题栏下 **93px**（48 + 自身 45），因为应用自己又 new 了一个 `DecorView`，两层都消费 | 视图树里出现两个 `DecorView`；修复"只根 decor 消费"后 → 45 | 自身 45 属于 E 类常量 |

### E 类：硬编码 / 布局常量

| 应用 | 页面 | 数值 | 配置方式（已验证/待验证） |
|---|---|---|---|
| 小红书 `com.xingin.xhs` | 搜索页顶部高亮条 | **40dp** | **已验证**：`res/layout/r/k3y.xml`、`r/k3v.xml` 里 `layout_height="40dp"`（aapt2 dump xmltree 证明，9.55.0/9.56.0 一致）。**注意这是"高度"不是"留白"**，它把高亮条当内容画，视觉上像空带 |
| QQ `com.tencent.mobileqq` | 会话页 | **31px** | 运行时 `RelativeLayout topMargin=31`（视图树），来源待定位（疑似代码设置） |
| 安居客 `com.anjuke.android.app` | 首页 | **44px** | 已解包：`resources.arsc`（10 万行）里**没有任何 44dp 的 dimen**；含 `AjkShadowLayout` 的候选布局里 44dp 只作为 `layout_height` 出现 → 结论是**代码里的常量**。运行时结构：`CollapsingToolbarLayout → Toolbar(48..142) → LinearLayout(92..142) MARG(top=44)` |
| 贝壳 `com.lianjia.beike` | 首页 | **44px** | 未解包定位；运行时是头部蓝色渐变带（`AppHeaderView` 类似结构），推测同为代码常量 |
| 腾讯新闻 `com.tencent.news` | 首页 | **30px** 占位 + **175** 备用 header | 30 是 `LinearLayout MARG(top=30)`；175 是当 `status_bar_height` 返回 0 时切到的另一套布局（`MARG(top=175)`、nav 背景 261） |

**这一类的共同点**：它们不读 insets，留白来自"应用自己的设计常量"，且这个常量通常**小于** caption 高度（30/31/40/44 < 48）。
所以在"框架预留 48 + 应用再留 B"的模型下必然多出 B；在"框架预留 48−状态栏高度 + 应用留 30"的模型下又取决于 B 是否恰好等于 30。

要兼容这一类，框架必须先知道 **B（应用自己留了多少）**，只有两条路：
1. **运行时测量**：insets 消费 + 布局完成后，量出"应用内容实际的顶部留白"，再把框架预留设成 `max(0, caption − B)`；
2. **按应用配置**（用户已明确排除）。

第 1 条是可行的，但需要一个可靠的"B 测量"定义（例如：`contentRoot` 子树里第一个可见且高度 > 0 的、绘制内容的 view 的 top，减去 `contentRoot` 自身的 top，再减去 `contentRoot` 的 padding）。这也是这轮采数据要回答的核心问题之一。

### F 类：依赖窗口位置

| 应用 | 页面 | 表现 | 证据 |
|---|---|---|---|
| 豆瓣 `com.douban.frodo` | `SplashActivity`（承载主页） | 内容贴到标题栏下，**搜索行被标题栏压住 30px** | 窗口 flag：`fl=LAYOUT_IN_SCREEN LAYOUT_INSET_DECOR`、`pfl=EDGE_TO_EDGE_ENFORCED FIT_INSETS_CONTROLLED`；视图树 `AppHeaderView 0..60 PAD(top=12)`；日志 `statusBarInset=Insets{0,30,0,0}`（说明它拿到了 30 却没用）；dex 里 `status_bar_height` ×16、`setDecorFitsSystemWindows` ×5 |

### G 类：容器丢弃 margin

历史上京东/应用宝的 content root 被塞进 swipe-back 容器，`MarginLayoutParams` 不生效 → 框架加的 margin 被吞掉。需要 `findInsetTargetView` 的兜底。
本轮日志的 `tree` 块可以直接看出 content root 的父链是否被改写。

### H 类：全屏窗口

腾讯视频全屏、bilibili 全屏：没有 caption，`captionTop=0`，走 AOSP 状态栏逻辑，正常情况下不需要特殊处理。

## 3. 已知的应用侧 API 使用情况（dex 统计，用于判断分类）

| 应用 | status_bar_height | getInsets | getInsetsIgnoringVisibility | getStableInsets | getWindowVisibleDisplayFrame | getRootWindowInsets | setOnApplyWindowInsetsListener | setDecorFitsSystemWindows |
|---|---|---|---|---|---|---|---|---|
| 微博 | 11 | 6 | 1 | 0 | 16 | 10 | 2 | — |
| 安居客 | 10 | 1 | 2 | 0 | 10 | 9 | — | — |
| 小红书 | 11 | — | — | — | — | — | — | — |
| 京东 | 11 | — | — | — | — | — | — | — |
| 豆瓣 | 16 | 27 | 4 | 1 | 12 | 14 | 12 | 5 |

（"—" = 未统计）

## 4. 本轮采数据要跑的命令

```bash
adb shell setprop log.tag.DesktopInsets DEBUG

# 每个应用：
adb shell logcat -c
# 打开应用、进到目标页面、必要时转屏/全屏
adb logcat -d -s DesktopInsets > <app>.log
adb shell cmd window dump-visible-window-views > /sdcard/<app>.zip
adb pull /sdcard/<app>.zip
```

日志里每种行代表：

| 行 | 含义 |
|---|---|
| `vri: type=... flags=[...] caption=... statusBars=... navBars=... stable=... forceConsuming=[...]` | 窗口拿到的 insets（Shell 发布值）+ 窗口类型和关键 flag |
| `decor: decorFits=... fullscreen=... flags=[...] consuming=[...] consumed=Insets{...} lastTopInset=... captionInset=... statusBarInset=... contentRoot=...` | 框架实际消费了什么、给内容留了多少 |
| `tree:` 块 | 顶部视图树（前 3 个子节点、4 层）：每行 `Class[top..bottom pad=top/bottom marg=top/bottom lp=WxH]` → 直接看出应用是"margin 留白 / padding 留白 / 固定高度留白" |
| `dimen: process=... id=0x... data=... mode=... bounds=...` | 谁在进程里读了 `status_bar_height`（每个进程最多 24 条） |

判读示例：
- 应用自己留白 → `tree` 里 header 的 `top ≥ 30` 或 `pad=30`；
- 应用没留白 → `tree` 里第一个内容 view 的 `top` 就是 `contentRoot` 的 top（豆瓣类）；
- 应用留的是固定值 B → `tree` 里 header 的 `top` = B，且 `dimen` 行不出现。

## 5. 待补测的应用（建议这轮加进清单）

- 淘宝、天猫、支付宝、拼多多、知乎、B站(其他页)、快手、抖音、美团、QQ音乐、网易云音乐、钉钉、企业微信、WPS、百度网盘、Edge/Chrome、Gmail/YouTube(若有)
- 微信（尤其聊天/朋友圈/小程序）
- 系统应用：设置、文件、相机、相册

每个都只要 `DesktopInsets` 日志 + 一张窗口 dump 就能归类。

## 6. 最终结论（A/B 实测通过，2026-11-30）

四类问题的定性与修复方式（与第 1 节分类对应）：

| # | 问题 | 机制 | 修复（框架侧） | 对应分类 |
|---|---|---|---|---|
| 1 | 小红书首页正文钻到标题栏下 | 应用用 `SwipeBackLayout` 把 content root 重新挂到自己里面，`onLayout` 里丢掉 margin | 在 DecorView 视图树里重新找到"直接子 View"应用 insets（`findInsetTargetView`） | G |
| 2 | 腾讯视频横屏播放钻到标题栏下 | 应用在 DecorView 上重写 `onApplyWindowInsets`，且不使用 caption inset | `dispatchApplyWindowInsets` 里保证 caption inset 被消费 | C |
| 3 | 京东/应用宝等标题栏下 30px 缝 | 按手机模型写沉浸式 UI，读 `status_bar_height` 自己留白 | freeform 等约束下让应用进程读到 **1px**（不是 0） | A |
| 4 | bilibili 搜索页/快手播放页标题栏下 48px | `getInsetsIgnoringVisibility(systemBars())` 拿到 caption 的值（48），误当状态栏高度 | caption inset 对应用隐藏（应用读到 0） | B |

结论：**应用在自由窗口下不应处理 caption insets**——既不能丢弃，也不能误当成 statusBar 用于沉浸式留白；caption 偏移由框架负责。应用若通过 `getInsetsIgnoringVisibility` / `status_bar_height` 取值，在自由窗口下应读到 0（资源为 1px）。

**为什么是 1px 而不是 0**：腾讯新闻、QQ、头条等应用把 0 当非法值，会回退到各自的固定默认值（例如腾讯新闻的 175 分支），1px 可以避开这个分支。

**A/B 实测结果**（原先有问题的 20 个应用全部不再复现）：
京东、应用宝、小红书、腾讯视频、bilibili、淘宝、抖音、快手、快手极速版、爱奇艺、微博、闲鱼、头条、央视新闻、墨迹天气、美团、知乎、QQ、盒马、腾讯新闻。

**仍未解决（应用侧 hardcode，与系统 inset 无关）—— 已定位到具体布局与属性**：

| 应用 | 页面 | 数值 | APK 内位置 | 元素 / 属性 |
|---|---|---|---|---|
| 小红书 | 搜索页 | 40dp | `r/k3y.xml` 第 15 行 | `FrameLayout`，`layout_width=match_parent` + `layout_height=40dp`（全宽 40dp 条） |
| 安居客 | 首页 | 44dp | `res/ag/ala.xml` 第 143 / 186 行 | 约束布局子元素（`layout_width=0dp`、`layout_height=36dp`）的 `android:layout_marginTop=44dp` |
| 贝壳 | 首页 | 44dp | `res/-Ig.xml` 第 17 行 | `LinearLayout` 的 `layout_marginTop=44dp`（同元素还有 `minHeight=44dp`） |
| QQ | 会话页 | 31dp | `r/i/0d.xml` 第 12 行 | `LinearLayout` 的 `layout_marginTop=31dp`（同文件 `r/i/asu.xml` 也有） |

取证方式：`docs/FDE-patch-desc/tools/axml_scan.py`（AXML 扫描器，直接在 APK 里按维度值搜索 margin/padding/height，支持 `res/` 与混淆后的 `r/` 两种路径），再用 `aapt2 dump xmltree --file <entry>` 复核属性名。

> 更正：早期用 `resources.arsc` 搜 `44.0dip` 得出"安居客/贝壳没有 44dp 资源"的结论是**错的** —— 它们写死在**布局 XML 的字面值**里，而 `resources.arsc` 里看不到布局内的字面 dp。现在两处都已定位。

**这一类为什么框架无法自动得知**：44/44/31/40 都是布局里的字面值，与 insets 完全无关，框架只有两条路：(a) 运行时测量应用自己留白 B，把框架预留改成 `max(0, caption - B)`；(b) 按应用配置参数（已排除）。注意 B 的形态不同：安居客/贝壳/QQ 是**顶部 margin**，小红书是**全宽 40dp 高度元素**，所以测量公式要按形态分别处理。

如果需要把这几类也纳入框架处理，唯一不依赖应用名单的办法是**运行时测量应用自己留白的 B 值**，再把框架预留设为 `max(0, caption - B)`；这需要在 insets 消费 + 布局完成后采样，`tree:` 日志提供了所需的视图结构。是否要做取决于产品取舍。

## 7. 行为识别：应用是用哪个 API / flag 把自己摆到"状态栏下层"的

hardcode 的数值只是**结果**，不是机制。真正决定应用怎么排版的是下面这些调用/flag，框架现在都会打日志（`log.tag.DesktopInsets`）：

| 日志行 | 含义 | 对应行为 |
|---|---|---|
| `api: setDecorFitsSystemWindows(false) enforced=false` | 应用主动 opt-in edge-to-edge（AndroidX `enableEdgeToEdge()` 也走这里） | 应用认为自己画在系统栏后面 → 自己负责留白 |
| `api: setDecorFitsSystemWindows(true)` | 应用明确要求"decor 帮我 fit" | 期望框架留白 |
| `api: setFitsSystemWindows(true) view=...` | 传统 `fitsSystemWindows` 视图级 opt-in | 框架在该视图上消费 insets |
| `api: setOnApplyWindowInsetsListener(set=true) view=com.android.internal.policy.DecorView` | **第 3 类**：应用在 DecorView 上装 listener，会顶掉装饰处理 | 需要框架补跑 |
| `api: setOnApplyWindowInsetsListener(set=true) view=<应用自己的根容器>` | 应用在内容根上处理 insets | 会自己留白（第 2 类） |
| `api: setSystemUiVisibility(0x...)`（含 `0x400`/`0x100`） | 旧式沉浸式 flag（LAYOUT_FULLSCREEN / LAYOUT_STABLE） | 应用按沉浸式布局 |
| `api: addFlags(LAYOUT_IN_SCREEN LAYOUT_INSET_DECOR ...)` | 窗口被要求顶到系统栏下层 | 框架不会为它留状态栏 |
| `api: setStatusBarColor(...) / setNavigationBarColor(...)` | AndroidX edge-to-edge 的典型伴随调用 | 同上 |
| `vri: ... privateFlags=[FIT_INSETS_CONTROLLED EDGE_TO_EDGE_ENFORCED] cutoutMode=... sysUiVis=0x...` | 窗口最终状态 | 判断"是否强制 edge-to-edge" |
| `tree:` 里每个 view 的 `fits=true/false` | 视图级 fit 状态 | 谁在消费 insets |
| `dimen: process=... id=0x... data=...` | 应用读了 `status_bar_height` | 第 1 类 |
| `decor: ... consumed=Insets{...}` | 框架最终给内容留了多少 | 结果核对 |

**四类问题的行为特征**

| 类 | API/flag 特征 |
|---|---|
| 1 资源自留白（京东/应用宝/小红书首页/腾讯新闻） | 无 `setDecorFitsSystemWindows`；有 `dimen:` 行；`tree` 里出现 30px 占位或 padding |
| 2 inset 自留白（bilibili/快手播放页） | `setOnApplyWindowInsetsListener`（在内容根，不在 DecorView）；`tree` 里出现 48px 的 padding/margin |
| 3 listener 旁路（腾讯视频横屏） | `setOnApplyWindowInsetsListener` 的 `view=com.android.internal.policy.DecorView` |
| 4 完全依赖窗口位置（豆瓣等） | `setDecorFitsSystemWindows(false)` + `vri: flags=[LAYOUT_IN_SCREEN LAYOUT_INSET_DECOR]` + **没有** 任何 insets API、`tree` 里 0 留白 |
| 5 hardcode 常量（安居客/贝壳/QQ/小红书搜索页） | **完全没有** insets 相关 `api:` 行、**没有** `dimen:` 行，但 `tree` 里有一个固定偏移（margin 44/44/31 或全宽 40dp 高度元素） |
| 6 嵌套 DecorView（微博） | `tree` 里出现第二个 `DecorView` 节点 |
| 7 swipe-back 容器（小红书首页） | `tree` 里 content root 的父节点不是 `DecorView` |

> 第 5 类的行为特征是"**完全不参与** insets 协商"——这一点框架**可以自动识别**（没有 api/dimen 痕迹 + 存在固定偏移），因此"运行时测量 B"在设计上是可判定的，只是还需要定义"固定偏移"的度量方式。

## 8. 采集流程（跑全部应用时用）

```bash
# 0) 只做一次：确认日志能出来
adb shell setprop log.tag.DesktopInsets DEBUG
adb shell logcat -c
# 打开任意应用 3 秒
adb logcat -d -s DesktopInsets | head -20
#   期望看到 api: / vri: / decor: / tree: / dimen: 这几类行

# 1) 每个应用跑一次采集脚本（在仓库根目录）
adb shell setprop log.tag.DesktopInsets DEBUG      # 重启设备后需要重设
docs/FDE-patch-desc/tools/capture_insets_log.sh <标签> <包名>
#   例：capture_insets_log.sh douban com.douban.frodo
#   脚本会 force-stop → 拉起 → 等你操作 → 收 3 个文件到 logs/
```

不用脚本时，等价的三条命令：

```bash
adb shell setprop log.tag.DesktopInsets DEBUG
adb shell am force-stop <包名>          # 关键：让进程重新读 tag
adb shell logcat -c
# 打开应用并操作
adb logcat -d -s DesktopInsets > <标签>.log
adb shell cmd window dump-visible-window-views > /sdcard/w.zip && adb pull /sdcard/w.zip <标签>.zip
```

**注意事项**

- `Log.isLoggable()` 读的是 `log.tag.DesktopInsets`，**不是** `persist.log.tag.*`；重启后要重设；
- 结果按进程缓存：**先设 tag 再启动应用**，否则该进程可能一条都不打（脚本已自动 `force-stop`）；
- `dimen:` 每个进程最多 24 条、`tree:` 只打前 3 个子节点 × 4 层，所以一个应用一次采集即可，别把多个应用混在一个 log 里；
- 每个应用建议覆盖：冷启动首页 → 二级页/搜索页 → 横屏（视频类：播放后点横屏）→ 最大化/还原 → 退出；
- 标签建议用「应用名_页面」，例如 `douban_home`、`bilibili_search`、`tencentvideo_player_land`。

**每个应用要回传的三样东西**

| 文件 | 内容 | 用途 |
|---|---|---|
| `<标签>.log` | `api:` / `vri:` / `decor:` / `tree:` / `dimen:` | 归类、判定"参与/不参与 insets 协商" |
| `<标签>.zip` | `cmd window dump-visible-window-views` | 精确量顶部结构（absY、margin、padding） |
| `<标签>.windows.txt` | `dumpsys window windows` | 窗口 flags / insets source / frame |

有了 `.log` 里的 `api:` 行，就足以回答"这个应用是靠 `setDecorFitsSystemWindows` 还是 `fitsSystemWindows` / listener / 旧沉浸 flag 把自己放到状态栏下层的"，`.zip` 只是用来交叉核对数值。
