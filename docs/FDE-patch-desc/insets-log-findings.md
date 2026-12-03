# DesktopInsets 日志分析（2026-12-03 采集）

采集文件：`DesktopInsets.log`（17:34–17:41，7740 行，20 个进程/窗口）。
分析脚本：`docs/FDE-patch-desc/tools/analyze_insets_log.py`（另有 `pkg_table`/`final_state` 两种视图）。

## 1. 结论速览

| 结论 | 证据 |
|---|---|
| 框架为所有带装饰的应用窗口预留了 **48** | 所有应用窗口的 `decor:` 里 `consumed=Insets{top=48}`（`0` 只出现在 caption source 出现之前的瞬态 dispatch）|
| `status_bar_height` 已被替换为 **1px** | `dimen:` 行的 `data=256`（=1px，type=5 DIMENSION），`mode` 有 `5`(freeform) 和 `1`(display 配置) 两种 |
| caption inset 对用户应用**已隐藏** | 应用侧 `captionInset=Insets{0,0,0,0}`；只有 uid<10000 的系统应用（设置）仍看到 48 |
| 第 3 类（listener 顶掉装饰处理）在本批 20 个应用里**只有腾讯视频** | `listener@DecorView` 仅出现于 `com.tencent.qqlive` |
| 几乎所有应用都同时"读资源 + 在内容视图上装 listener" | 见下表 `api fingerprint` 与 `dimen` 列 |

## 2. 每个应用的证据表

| package | decorFits | consumed | dimen(data,mode) | API 特征（摘要） |
|---|---|---|---|---|
| com.jingdong.app.mall | false | 0/48 | 256,5 | `setDecorFitsSystemWindows(false) enforced=true`、`listener@MainFrameLayout/JDHomePager/...`、`setSystemUiVisibility(0x2500)` |
| com.tencent.android.qqdownloader | true | 0/48 | 256,5 | `listener@TXViewPager/HomePageViewPager/...`、`setSystemUiVisibility(0x2500)` |
| com.xingin.xhs | false | 0/48 | 256,1 / 256,5 | `setDecorFitsSystemWindows(false) enforced=true`、`listener@FitWindowsLinearLayout/TabBarView/...`、`setSystemUiVisibility(0x2710)` |
| tv.danmaku.bili | false/true | 0/48 | 256,1 / 256,5 | `setDecorFitsSystemWindows(false) enforced=false`、`listener@FitWindowsFrameLayout/RootFrameLayout/...` |
| com.tencent.qqlive | true | 48 | — | **`listener@DecorView`**、`addFlags(FULLSCREEN / LAYOUT_NO_LIMITS)`、`setStatusBarColor(...)` |
| com.tencent.news | true | 0/48 | — | `listener@HomeContentViewPager/ViewPager/...` |
| com.douban.frodo | false | 0/48 | 256,5 | `listener@CoordinatorLayout/AppBarLayout/...` |
| com.anjuke.android.app | true | 0/48 | 256,1 / 256,5 | `listener@AppBarLayout/CollapsingToolbarLayout/...` |
| com.lianjia.beike | true | 0/48 | 256,5 | `listener@FitWindowsLinearLayout/Home.../...` |
| com.smile.gifmaker | true | 0/48 | 256,5 | `listener@CoordinatorLayout/...` |
| com.ss.android.ugc.aweme | true | 0/48 | 256,5 | `listener@AndroidComposeView/ComposeView/...` |
| com.tencent.weread | true | 0/48 | 256,5 | `listener@AiChatWebView/CoordinatorLayout/...` |
| com.taobao.idlefish | — | — | 256,1 | `listener@m0/q0`（窗口未出现在日志里）|
| com.tencent.mtt | — | — | 256,1 | 无 api 行（窗口未出现）|
| com.android.settings | false | 0 | — | `setDecorFitsSystemWindows(false)`、`listener@AppBarLayout/CollapsingToolbarLayout/...`、`setFitsSystemWindows(true)@CollapsingToolbarLayout`（uid<10000，caption 仍可见）|
| com.android.launcher3 | false | 0 | 256,1 | 无 api 行；桌面窗口本身没有 caption |

> `consumed` 的 `0/48` 表示"同一窗口出现过 0（caption source 未发布时的瞬态）和 48（正常）"；只有 `48` 表示一直正常。

## 3. 关键发现

1. **设计按预期生效**：资源替换（1px）+ caption 对应用隐藏 + 框架预留 48，三条都对所有应用窗口成立。
2. **应用侧行为高度同质**：本批应用几乎都是"edge-to-edge 或 fitsSystemWindows + 在内容视图上装 `OnApplyWindowInsetsListener` + 读 `status_bar_height`"。因此第 1/2 类不是互斥的，而是同一应用的两种表现；框架的两条杠杆（资源 1px、caption 隐藏）正好覆盖这两条路径。
3. **第 3 类很罕见**：20 个应用里只有腾讯视频在 `DecorView` 上装 listener，说明"补跑装饰处理"这条修复的适用范围小但必要。
4. **第 4 类（完全不参与 insets）在本批里没有出现**：豆瓣、腾讯新闻都有内容视图监听器，它们之前"内容钻进标题栏"是"拿到了 caption 值但没有正确使用"（例如只在部分页面应用），不是完全不参与。
5. **`mode=1` 的读取也被替换成 1px**（unconditional 路径）：`launcher3`、`permissioncontroller`、`idlefish`、`tencent.mtt` 的读取都是 display 配置。这一条解决了"应用在窗口出现前读值并缓存"的问题，但**桌面 launcher 也会读到 1px**，需要单独确认桌面布局不受影响。

## 4. 风险与后续

| 项 | 说明 | 建议 |
|---|---|---|
| launcher 读到 1px | `com.android.launcher3` 的 `dimen` 为 `256,1`（1px, mode=1），它自己也是桌面 | 抓一次 `dumpsys window`/截图确认桌面顶部布局；若受影响，把 unconditional 限定为"非 launcher 进程"或"进程已有 freeform 窗口" |
| 安居客/贝壳 仍有 44 固定带 | 日志显示框架已预留 48、资源已 1px，剩余偏移来自布局字面值（`res/ag/ala.xml` / `res/-Ig.xml` 的 `layout_marginTop=44dp`）| 需要"运行时测量应用自身留白 B"或按应用配置；见主文档第 6/7 节 |
| idlefish / tencent.mtt 数据不全 | 只有 `dimen`/`api` 行，没有窗口的 `decor:`/`tree:` | 重新采集：打开应用后停留 3 秒再收日志 |
| 腾讯视频 `LAYOUT_NO_LIMITS` | `addFlags(LAYOUT_NO_LIMITS)` 会让 `clearsCompatInsets` 生效、`lastTopInset=0` | 抓一次播放页横屏日志确认 `consumed=48` 仍成立 |
| 系统应用（settings 等）caption 仍可见 | uid<10000 不走兼容路径 | 预期行为，若要统一可放开 uid 限制（风险：SystemUI 自己的布局）|

## 5. 复现分析

```bash
python docs/FDE-patch-desc/tools/analyze_insets_log.py DesktopInsets.log summary.md
```

脚本输出每个窗口的 `decorFits / consumed / B / reads_sbh / class`，以及按包聚合的证据表（`api fingerprint`、`dimen`、`consumed` 集合）。
