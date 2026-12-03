# 每个 API / flag 到底是怎么起作用的

> 对应 `DesktopInsets` 日志里的特征值（`api:` 行、`vri: flags/privateFlags`、`decor: consuming/consumed`）。
> 引用均来自本仓库代码（`frameworks/base`）。

## 0. 一次 insets 的完整链路（先看这个，后面每条都在链路的某一段生效）

```
服务器 (system_server)
  InsetsState（各 InsetsSource，带 flags）+ InsetsPolicy.adjustInsetsForWindow()
        │   浮动窗口：只保留 caption / IME，statusBars、navigationBars 被丢弃
        ▼
应用进程 ViewRootImpl.getWindowInsets()
        │   InsetsController.calculateInsets(...) → WindowInsets（含 force-converting 信息）
        ▼
ViewRootImpl.dispatchApplyInsets() → DecorView.dispatchApplyWindowInsets(insets)
        │   View.dispatchApplyWindowInsets：**有 listener 就只调 listener**，否则 onApplyWindowInsets
        ▼
DecorView.onApplyWindowInsets → updateColorViews()
        │   按 consumingTypes 算出要消费的 Insets（caption / statusBars / navBars）
        │   把消费量作为 margin 加给内容根（mContentRoot 或其宿主视图）
        ▼
insets.inset(consumed) 之后传给子树 → ViewGroup.dispatchApplyWindowInsets → 子视图
```

**核心规则：谁先消费，谁拿走了那一段；后面的人只能看到剩余部分（`insets.inset()`）。**

## 1. `Window.setDecorFitsSystemWindows(false)`（应用主动 edge-to-edge）

| 项 | 内容 |
|---|---|
| 落点 | `PhoneWindow.setDecorFitsSystemWindows()`：`mDecorFitsSystemWindows=false` → `applyDecorFitsSystemWindows()` → `ViewRootImpl.setOnContentApplyWindowInsetsListener(null)`；`PhoneWindow.generateLayout()` 另外 `setFlags(FLAG_LAYOUT_IN_SCREEN \| FLAG_LAYOUT_INSET_DECOR, ...)` |
| 改了什么 | ① 框架不再把 insets 自动套到内容视图；② 窗口带上 `LAYOUT_IN_SCREEN(0x100)`、`LAYOUT_INSET_DECOR(0x10000)` |
| 影响哪个判断 | `DecorView.updateColorViews()` 里 `consumingTypes \|= statusBars` 的两个条件都要求 `(attrs.flags & (FLAG_LAYOUT_IN_SCREEN\|FLAG_LAYOUT_INSET_DECOR)) == 0` → 全部不成立 |
| 布局后果 | 框架**完全不为该窗口留白**，内容从 y=0 开始，全靠应用自己的 listener |
| 日志表现 | `api: setDecorFitsSystemWindows(false) enforced=…`；`vri: flags=[LAYOUT_IN_SCREEN LAYOUT_INSET_DECOR …]`；`decor: consuming` 不含 statusBars |

## 2. `View.setFitsSystemWindows(true)`（视图级 fit）

| 项 | 内容 |
|---|---|
| 落点 | `View.setFitsSystemWindows` → `setFlags(FITS_SYSTEM_WINDOWS)`；派发时 `View.onApplyWindowInsets` → `fitSystemWindowsInt(rect)` → `computeFitSystemWindows()` + `applyInsets()` → `internalSetPadding(...)`，然后返回 `insets.consumeSystemWindowInsets()` |
| 改了什么 | 该视图把自己的 **padding** 设为系统栏尺寸，并把 `systemWindowInsets` **消费掉** |
| 生效前提 | 视图要真的收到 insets（祖先没先消费）；本树还有 `PFLAG4_FRAMEWORK_OPTIONAL_FITS_SYSTEM_WINDOWS` 这条可选路径 |
| 布局后果 | 视图自身被 padding 撑开，子树看到 0 → 一次不留白、一次不留白 |
| 日志表现 | `api: setFitsSystemWindows(true) view=…`；`tree:` 中 `fits=true pad=…` |

## 3. `View.setOnApplyWindowInsetsListener(...)`（最关键的分层开关）

| 项 | 内容 |
|---|---|
| 落点 | `View.dispatchApplyWindowInsets()`：**有 listener 就 `return listener.onApplyWindowInsets(this, insets)`，完全不调用 `onApplyWindowInsets`** |
| 装在 DecorView | 装饰处理（`updateColorViews` 的 caption 消费、系统栏颜色）**整体不执行** → 内容不会被框架抬高（第 3 类，腾讯视频）。本项目修复：`DecorView.dispatchApplyWindowInsets` 覆写里检测到这种情况后补跑 `updateColorViews` |
| 装在内容视图 | 正常行为：应用自己决定 padding，框架只在 DecorView 层消费 caption |
| 布局后果 | 由 listener 的返回值决定子树还能看到多少 insets（返回 `CONSUMED` 则子树全为 0） |
| 日志表现 | `api: setOnApplyWindowInsetsListener(set=true) view=…`（`view=…DecorView` = 第 3 类）；`decor: …` 里 `consuming=[none]` 常见于这种窗口 |

## 4. `View.setSystemUiVisibility(...)`（旧式沉浸 flag）

| 项 | 内容 |
|---|---|
| 落点 | 写 `mSystemUiVisibility`，汇总进窗口的 `systemUiVisibility`（`ViewRootImpl.mAttachInfo` / `attrs`） |
| 关键值 | `LAYOUT_STABLE=0x100`、`LAYOUT_HIDE_NAVIGATION=0x200`、`LAYOUT_FULLSCREEN=0x400`、`FULLSCREEN=0x4`；日志里常见 `0x500`=STABLE+LAYOUT_FULLSCREEN、`0x2500`、`0x2700`、`0x2710` |
| 影响哪个判断 | `DecorView.updateColorViews`：`fullscreen`（`SYSTEM_UI_FLAG_FULLSCREEN`）、`hideStatusBar`、`hideCaptionBar` → 决定 `consumingCaptionBar`/`statusBars` 是否被消费 |
| 布局后果 | 旧式沉浸应用靠它让框架别留白，自己画状态栏背景 |
| 日志表现 | `api: setSystemUiVisibility(0x…) view=…DecorView`（应用通常在 DecorView 上设）；`vri: sysUiVis=0x…` |

## 5. `Window.addFlags(FLAG_LAYOUT_IN_SCREEN / FLAG_LAYOUT_INSET_DECOR)`

- `FLAG_LAYOUT_IN_SCREEN = 0x00000100`、`FLAG_LAYOUT_INSET_DECOR = 0x00010000`。
- 效果与第 1 条的 ② 相同：让 `DecorView` 的 statusBars 消费条件整体失效 → 框架不留白。
- 日志：`vri: flags=[LAYOUT_IN_SCREEN LAYOUT_INSET_DECOR …]`。

## 6. `Window.addFlags(FLAG_LAYOUT_NO_LIMITS)`

- `FLAG_LAYOUT_NO_LIMITS = 0x00000200`。
- 落点：`InsetsState.clearsCompatInsets(windowType, windowFlags, activityType, forceConsumingTypes)`：需要 `LAYOUT_NO_LIMITS`，且窗口类型不是壁纸/系统错误，且不是"有 force-consuming 的 standard activity"。
- 效果：`systemInsets = NONE` → `DecorView.mLastTopInset = 0` → **所有兼容 insets 清零**（"我可以画到屏幕任何地方"）。
- 日志：`addFlags(LAYOUT_NO_LIMITS)`（腾讯视频有）；`decor: lastTopInset=0`。

## 7. `FLAG_TRANSLUCENT_STATUS` / `FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS` / `FLAG_FULLSCREEN`

| flag | 值 | 作用 |
|---|---|---|
| `FLAG_TRANSLUCENT_STATUS` | `0x04000000` | 旧式半透明状态栏：让窗口延伸到状态栏下，状态栏半透明（已废弃但仍有效） |
| `FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS` | `0x80000000` | 允许窗口绘制系统栏背景；`setStatusBarColor()` 会**隐式**加上它 |
| `FLAG_FULLSCREEN` | `0x00000400` | `DecorView.fullscreen=true` → `hideStatusBar`/`hideCaptionBar` 成立 → 触发 caption/statusBar 的 force-consuming 消费 |

## 8. `Window.setStatusBarColor()` / `setNavigationBarColor()`

- 落点：`PhoneWindow` 保存颜色、隐式 `addFlags(DRAWS_SYSTEM_BAR_BACKGROUNDS)`、把 `APPEARANCE_LIGHT_STATUS_BARS(1<<3)` 等同步给 `InsetsController`。
- 影响：`DecorView.isOpaqueCaptionBar = customizableWindowHeaders() && (appearance & APPEARANCE_TRANSPARENT_CAPTION_BAR_BACKGROUND(1<<7)) == 0`，直接决定 `consumingOpaqueCaptionBar` 是否成立；同时决定系统栏图标明暗。
- 布局后果：间接——决定"caption 到底算不算要消费的高度"。

## 9. Shell 侧 `InsetsSource` 的 force-consuming flags（本项目 caption 的关键）

| 项 | 内容 |
|---|---|
| 发布 | `WindowDecorationInsets.kt` 用 `FLAG_FORCE_CONSUMING`（0x4）和 `FLAG_FORCE_CONSUMING_OPAQUE_CAPTION_BAR`（0x10）发布 caption source |
| 服务端 | `InsetsState.calculateInsets` 把带 flag 的 source 汇总成 `WindowInsets.getForceConsumingTypes()` / `isForceConsumingOpaqueCaptionBar()` |
| 应用端判断 | `DecorView.updateColorViews`：`consumingCaptionBar = (forceConsumingTypes & captionBar) != 0 && hideCaptionBar`；`consumingOpaqueCaptionBar = isForceConsumingOpaqueCaptionBar() && isOpaqueCaptionBar` |
| 结论 | 两个条件都要求"应用当前确实看不到 caption"或"caption 不透明"。**透明 caption + 非全屏**的窗口 → `consuming=[none]` → caption 不消费（日志里就是这种） |

## 10. `fitInsetsTypes` / `fitInsetsSides` + `PRIVATE_FLAG_FIT_INSETS_CONTROLLED`

- `setDecorFitsSystemWindows()` 会给窗口打上 `PRIVATE_FLAG_FIT_INSETS_CONTROLLED (1<<28)`，并把 `fitInsetsTypes` 设为 `0`（e2e）或 `systemBars()|displayCutout()`（默认）。
- `ViewRootImpl` 用 `attrs.getFitInsetsTypes()` 决定 `WindowInsets` 的兼容类型集合，从而决定**旧 API** 的返回值：`getSystemWindowInsetTop()`、`getSystemWindowInsets()`。
- 所以 e2e 应用用旧 API 读状态栏得到 0 不是 bug，而是 `fitInsetsTypes=0` 的直接结果；日志里 `vri: privateFlags=[FIT_INSETS_CONTROLLED …]`。

## 11. 服务器 `InsetsPolicy.adjustInsetsForWindow`（为什么自由窗口里 `statusBars` 是 0）

```java
if (WindowConfiguration.isFloating(windowingMode) || …) {
    // Keep frames, caption, and IME.
    int types = WindowInsets.Type.captionBar();
    …
}
```

浮动窗口中，除 caption/IME 之外的 source（statusBars、navigationBars）都被丢弃 →
应用读到 `getInsets(statusBars()) = 0`。
**这就是"自由窗口里应用顶部状态栏 inset 应该是 0"的实现来源**；本项目给应用报告的 1px/0 与此一致。

## 12. 本项目四条修复分别作用在链路的哪一段

| 修复 | 作用点 | 影响的判断 |
|---|---|---|
| ① swipe-back 容器丢 margin | `DecorView.applyConsumedInsets(findInsetTargetView())` | 消费量落到"托管内容根的宿主视图"而不是被吞掉 |
| ② listener 顶掉装饰处理 | `DecorView.dispatchApplyWindowInsets` 补跑 `updateColorViews` | 让第 3 类窗口仍然拿到 caption 高度 |
| ③ 读 `status_bar_height` 留白 | `ResourcesImpl.getValue` → 1px | 应用侧那 30px 占位归零 |
| ④ 把 caption 当状态栏用 | `ViewRootImpl`/`WindowMetricsController` 隐藏 caption inset | 应用 `getInsetsIgnoringVisibility(systemBars())` 拿到 0，不再误用 48 |

## 13. 交互矩阵（为什么单独看每个 flag 不够）

| 组合 | 结果 |
|---|---|
| `decorFitsSystemWindows=false` + `LAYOUT_IN_SCREEN|LAYOUT_INSET_DECOR` | 框架完全不留白（第 1 条） |
| `decorFitsSystemWindows=true` 但自由窗口 | `mLastTopInset=0` → `statusBars` 消费条件不成立 → 框架也不留白（**本项目靠 caption 预留补上**）|
| `fitsSystemWindows=true` 但祖先已消费 | 该视图拿不到 insets，padding 为 0 |
| `hideCaptionBar=false` 且 caption 透明 | `consumingCaptionBar`/`consumingOpaqueCaptionBar` 都不成立 → caption 不消费 |
| `LAYOUT_NO_LIMITS` | 所有兼容 insets 被清零，`lastTopInset=0` |
| 应用在 DecorView 上装 listener | `updateColorViews` 不执行（除非框架补跑）|

