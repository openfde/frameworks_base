# 定制单屏 Recents 与 Android 17 Multi-Desk 架构深度解析

> 本文档面向熟悉 Android WindowManager / SurfaceFlinger / Transitions 机制的 Framework 工程师，系统梳理 Android 17 新的多桌面（Desk）架构、AOSP 原生 Live Tile 的机制与局限，以及本方案如何通过 **Launcher3 + WM Shell + WM Core 协作** 实现“高斯模糊背景 + 多桌面/全屏实时内容切换 + 跨桌面拖拽不退出 + 零闪烁交接”。

---

## 一、Android 17 Multi-Desk（多桌面）架构基础

在早期 Android Freeform 中，所有自由窗口都平铺在 `DefaultTaskDisplayArea` 下，彼此是兄弟 RootTask。Android 17 引入了 **Multi-Desk（多虚拟桌面）** 架构，核心变化是**用一层新的容器 RootTask 来管理每个桌面**：

### 1. WindowHierarchy（窗口树）结构
实际在设备上 `dumpsys activity containers` 可以看到如下层级：

```mermaid
flowchart TD
    TDA["DefaultTaskDisplayArea (mode=FREEFORM)"]
    TDA --> HomeRoot["Task=1 (RootHomeTask, type=HOME, layer=0)"]
    HomeRoot --> HomeLeaf["Task=167 (QuickstepLauncher)"]

    TDA --> DeskA["Task=6 (Desk RootTask, mode=FREEFORM)"]
    DeskA --> App1["Task=149 (Settings, FREEFORM)"]
    DeskA --> App2["Task=152 (DeskClock, FREEFORM)"]

    TDA --> MinDeskA["Task=7 (MinimizedDesk_6, 存放桌面6最小化窗口)"]
    TDA --> DeskB["Task=155 (Desk RootTask, mode=FREEFORM)"]
    DeskB --> App3["Task=157 (TaskManager, FREEFORM)"]

    TDA --> FsApp["Task=169 (独立全屏应用, mode=FULLSCREEN)"]
```

关键概念：
1. **每个 Desk 本身是一个 RootTask（`DesksOrganizer` 创建并管理）**：
   - 桌面内的所有 Freeform 应用是这个 Desk RootTask 的 **子 Task（leaf task）**；
   - 切换桌面本质上就是把目标 Desk RootTask `reorder(..., onTop=true)` 并激活（`activateDesk`），同时把旧 Desk 压到底部或隐藏；
   - 每个 Desk 对应一个 `MinimizedDesk_<id>` RootTask（最小化窗口通过 `reparent` 移入其中，而非仅仅 `moveTaskToBack`）。
2. **独立全屏应用不在任何 Desk 内**：
   - 全屏 Task 的 `parentTaskId == INVALID_TASK_ID`，直接挂在 `DefaultTaskDisplayArea` 下，与各个 Desk RootTask 是兄弟关系。
3. **状态管理核心类（WM Shell 侧）**：
   - `DesktopRepository`：内存 + 持久化状态源，记录 `deskIds`、每个 Desk 里的 `activeTasks` / `visibleTasks` / `minimizedTasks`、`activeDeskId` 以及 `getDeskPosition()`（桌面顺序）。
   - `DesksOrganizer`（`RootTaskDesksOrganizer`）：封装 `WindowContainerTransaction`（WCT）对 Desk RootTask 的增删、激活、停用、窗口 reparent。
   - `DesktopTaskChangeListener` / `DesktopRemoteListener`：监听 WM Core 回传的 `onTaskInfoChanged` / `onTaskMovingToFront` / `onTaskMovingToBack` / `onTaskAppearingInDesk`，同步更新 `DesktopRepository` 并通过 `IDesktopTaskListener` 通知 Launcher。
   - **`DesktopTasksController`**：整个桌面模式的大脑，协调上述所有模块及 Shell Transitions。

---

## 二、AOSP 原生 Live Tile 的原理与三大限制

### 1. 什么是 Live Tile？它是怎么工作的？
在 AOSP 原生 Recents 里，当你从应用或桌面进入最近任务时，**当前离开的那个应用/桌面在 Recents 里看到的不是静态截图，而是正在实时渲染的活窗口**，这就是 **Live Tile**。

它的底层完全依赖 **`RecentsTransition`（瞬态启动 Transient Launch）**：

1. 按 Recents 键后，`OverviewCommandHelper` → `AbsSwipeUpHandler` 发起一个 `TRANSIT_TO_FRONT` 类型的 `RecentsTransition`，标记 `Launcher`（Home）为 **Transient Launch**。
2. WM Core 启动 `RecentsTransition` 时：
   - **暂停但不销毁**原前台应用/Desk（归入 `mPausingTasks` / `mTransientHideTasks`），其 Activity 保持 `RESUMED / visible`，GPU 仍在持续出帧；
   - `RecentsTransitionHandler` 为每个参与转场的 Task 创建临时 **Animation Leash（`RemoteAnimationTarget.leash`）**，通过 Binder 交给 Launcher；
   - 层级上把 `mPausingTasks` 抬到 `aboveLayers`（**Launcher 上方**），把 `Home` 放在 `belowLayers`（**Launcher 下方**），壁纸在最底。
3. 动画期间，Launcher 里的 `TaskViewSimulator` 每帧计算 `Matrix`（缩放 + 平移）和 `WindowCrop`，通过 `SurfaceTransactionApplier` 直接操作 `RemoteAnimationTarget.leash`，让活窗口像贴纸一样跟手/平铺飞到舞台位置。
4. **原生 Recents 停留在概览页时，`RecentsTransition` 一直处于“挂起未结束”状态**，直到你点某个卡片退出或回桌面时，才调用 `mRecentsAnimationController.finish(toHome, ...)` 结束转场。

### 2. 为什么原生 Live Tile 无法满足我们的需求？（三大硬限制）

| 限制 | 原生 Live Tile 为什么做不到 |
|---|---|
| **限制 1：只能保活“进入时那一个”Task/Desk** | `RecentsTransition` 启动时已锁定 `mPausingTasks`。你在概览页切换到**桌面 2** 或**另一个全屏应用**时，它们不在 `mPausingTasks` 里，也没有动画 leash，原生 Recents 只能显示静态 `TaskThumbnail` 截图，无法实时渲染。 |
| **限制 2：挂起的 RecentsTransition 极脆弱，一动 WM 层级就崩/退出** | 只要你在概览中触发任何新的 Shell Transition（比如把窗口 `reparent` 到另一个桌面、新建/关闭桌面、激活其他桌面），`RecentsTransitionHandler.mergeAnimation()` 或 `DesktopRemoteListener.onTaskAppearingInDesk` 就会强制 `cancel()` 或 `finish()` 整个 Recents，直接把你踢出概览页（你前面遇到的“拖过去马上退出 recents”正是这个机制）。 |
| **限制 3：活窗口在 Launcher 上方，Z-Order 和输入事件受限** | Live Tile 期间应用窗口在 `aboveLayers`（Launcher 之上），Launcher 无法在应用窗口上方绘制半透明毛玻璃、悬停边框、拖拽缩略图 Ghost 或顶部覆盖 UI；同时 `InputDispatcher` 必须靠 `InputConsumer` 拦截，手势很容易穿透到真实应用窗口。 |

---

## 三、本方案的核心架构原理

为了同时突破 Live Tile 的三大限制，又保留原生进入 Recents 时的丝滑平铺入场动画，本方案采用了 **“两阶段接力 + 反转 Z-Order 挖洞”** 架构：

- **阶段一（入场动画 ~250ms）**：**复用 AOSP 原生 `RecentsTransition` + `OrganizeDesktopTasksUseCase` 平铺动画**。我们让 `BaseContainerInterface.calculateTaskSize` 与我们的舞台尺寸完全对齐（[CustomRecentsModels.kt](file:///d:/code/packages_apps_launcher3/quickstep/src/com/android/quickstep/views/customrecents/CustomRecentsModels.kt#L55)），同时让模糊壁纸与顶部条随 `contentAlpha * (1 - fullscreenProgress)` 逐帧同步渐显。
- **阶段二（概览稳态）**：动画一结束，**立刻原子性地结束 `RecentsTransition`**，由 WM Shell（[DesktopTasksController.kt](file:///D:/android17/base_yesterday/libs/WindowManager/Shell/src/com/android/wm/shell/desktopmode/DesktopTasksController.kt#L1980)）接管稳态展示，彻底摆脱 Live Tile 的束缚！

### 稳态核心原理：三层协作机制

```mermaid
flowchart TB
    subgraph SF["SurfaceFlinger 合成层（从上到下 Z-Order）"]
        L3["Layer 30000: RootHomeTask (Launcher / CustomRecentsRootView)<br/>顶部桌面条 + 拖拽 Ghost + 100% 不透明高斯模糊壁纸<br/>通过 Canvas.clipOutPath 精准挖出透明圆角洞"]
        L2["Layer 1..N: 当前预览的 Desk RootTask 或 Fullscreen Task<br/>WM Shell 直接对 Task Leash 施加 setPosition / setMatrix / setWindowCrop<br/>实时渲染，透过上层透明圆角洞完整露出来"]
        L1["非当前预览的其他 Desk / Fullscreen Task<br/>通过 WCT setHidden(token, true) 隐藏（不渲染、不抢焦点）"]
        L0["系统壁纸层（仅用于取图镜像，稳态被不透明模糊背景完全遮盖）"]
    end

    L3 -. "透明圆角洞（露出实时内容）" .-> L2
    L3 -. "全部触摸/鼠标事件由 Launcher 独占拦截" .-> L2
```

这背后有 **4 个关键系统机制** 缺一不可：

1. **为什么 `RecentsTransition` 结束后，底下的应用还能“活着实时渲染”？**
   - 正常情况下，Home（Launcher）在最顶层且是不透明（`occludesParent = true`）的，WM Core 会立刻把 Home 下面的所有 Task 标记为 `invisible` 并 `STOPPED`。
   - 本方案在 WM Shell 侧对 Home Task 设置 **`wct.setForceTranslucent(homeTask.token, true)`**（对应 WM Core `TaskFragment.mForceTranslucent`）。
   - 一旦 Home 变成半透明，WM Core 的 `ensureActivitiesVisible()` 就会判定紧贴在 Home 下方的那个 Desk（或 Fullscreen Task）**依然可见且处于 `RESUMED` 状态**，应用进程继续正常出帧！
   - 同时，把**所有非当前预览的 Desk 和 Fullscreen RootTask** 全部 `wct.setHidden(token, true)`（记录在 `overviewHiddenTokens`），确保底层**有且仅有当前选中的那一个桌面/应用**处于可见活跃状态，既省 GPU 又避免别的桌面漏出来。

2. **为什么 Launcher 能画在应用上面、且点击/拖拽不会点透到应用里？**
   - Framework 的 `TaskDisplayArea.assignRootTaskOrdering()` 有个铁律：**永远把 `ACTIVITY_TYPE_HOME` 的 `RootHomeTask` 放在 `layer = 0`（最底层）**，即使它在窗口树逻辑顺序上位于顶层！
   - 这导致在 SurfaceFlinger 和 `InputDispatcher` 里，普通的 Freeform Desk（layer > 0）其实盖在 Launcher 上面——既会遮挡我们的 UI，又会截走鼠标点击。
   - 本方案在概览会话期间，通过 `SurfaceControl.Transaction.setLayer(homeLeash, 30000)`（`OVERVIEW_HOME_ELEVATED_LAYER`）**把 `RootHomeTask` 的 Surface 层级临时抬高到 `30000`**（退出时还原为 `0`）。
   - 这一招同时解决了**显示层级**（Launcher 盖住应用，顶部条/悬停框/拖拽 Ghost 永远在最上面）和**输入归属**（`InputDispatcher` 按 Surface 层级命中，所有触摸/鼠标事件 100% 进 Launcher，绝不点透到下方真实应用）。

3. **既然 Launcher 盖在应用上面，怎么让应用窗口露出来且边缘不糊？**
   - [CustomRecentsBackdropView.kt](file:///d:/code/packages_apps_launcher3/quickstep/src/com/android/quickstep/views/customrecents/CustomRecentsBackdropView.kt) 采用**父子双层视图结构**：
     - 子 View（`BlurSurfaceView`）：通过 `WindowManagerGlobal.mirrorWallpaperSurface` + 临时父容器同步 `apply(true)` + `ScreenCaptureInternal.captureLayers` 抓取真实系统壁纸，绘制 100% 不透明底图，并挂载 GPU `RenderEffect.createBlurEffect(...)` 做实时高斯模糊。
     - 父 View（`CustomRecentsBackdropView`）：在 `dispatchDraw(canvas)` 中，**在子 View 模糊效果之外**调用 `canvas.clipOutPath(cutoutPath)` 挖出与下方应用窗口完全重合的圆角透明洞！
   - 这样既不会把模糊光晕渗进应用窗口边缘，又保证了洞外 100% 不透明（杜绝下方窗口阴影/残影外泄），洞内 100% 透明（实时活窗口清晰透出）。

4. **怎么让底下的应用窗口精准缩放到“平铺（Exploded）”位置，并和 Launcher 挖洞严丝合缝？**
   - 布局计算在 Launcher 侧统一完成（[CustomRecentsModels.kt](file:///d:/code/packages_apps_launcher3/quickstep/src/com/android/quickstep/views/customrecents/CustomRecentsModels.kt#L138)）：直接复用 AOSP 的 `OrganizeDesktopTasksUseCase`，使用与原生 `DesktopTaskView` 完全一致的 `BaseContainerInterface.getTaskDimension(dp)` 和等比 `widthScale`，算出每个窗口的：
     - **`screenRect`**（全屏显示坐标系）：发给 WM Shell 的 `presentOverviewItem()`，WM Shell 直接对目标 Task 的 `SurfaceControl` 执行 `setPosition` + `setMatrix(scaleX, scaleY)` + `setWindowCrop`（**纯 SurfaceFlinger 变换，不触发应用 `onConfigurationChanged` 或重排！**）；
     - **`localRect`**（扣除 `DragLayer` 顶部状态栏偏移 `rootScreenY = 30px` 后的 View 本地坐标）：用于 `clipOutPath` 挖洞、悬停框绘制和拖拽命中检测。

---

## 四、核心流程时序图

### 1. 进入 Recents 的零闪烁原子交接流程

```mermaid
sequenceDiagram
    participant L as Launcher3 (CustomRecentsRootView)
    participant A as AOSP AbsSwipeUpHandler
    participant R as WM Shell RecentsTransitionHandler
    participant D as WM Shell DesktopTasksController
    participant C as WM Core (WindowOrganizerController)

    Note over L,C: 阶段一：入场动画（~250ms，RecentsTransition 运行中）
    A->>L: onStateTransitionStart(BACKGROUND_APP) & onGestureAnimationStart(groupedTaskInfo)
    L->>D: getOverviewState() (只读 1ms，预绑定顶部桌面条 + 缩略图)
    loop 每帧 VSYNC
        A->>L: setFullscreenProgress(1.0 -> 0.0)
        L->>L: CustomRecentsRootView.alpha = contentAlpha * (1 - fs) (模糊壁纸 + 顶部条同步渐显)
        A->>R: TaskViewSimulator 更新应用 leash 到平铺坐标 (过滤 0 缩放退化矩阵)
    end

    Note over L,C: 阶段二：动画结束，零闪烁原子交接
    A->>L: onStateTransitionComplete(OVERVIEW)
    L->>D: enterOverviewSession() (检测到 recentsRunning=true，延迟修改 WCT/Layer)
    L->>D: presentOverviewItem() (只登记目标平铺坐标，不提前变换 Surface)
    L->>L: backdropView.setLiveCutouts(holes) + invalidate()
    L->>L: registerFrameCommitCallback() 等待已挖洞帧提交给 SurfaceFlinger
    L->>R: finishRecentsAnimation(toHome=true)
    R->>D: applyToFinishWct(wct): Home forceTranslucent=true + 隐藏其他桌面 + 保留当前桌面
    R->>D: applyToFinishTransaction(mFinishT): Home layer=30000 + 当前窗口平铺矩阵 + show
    R->>C: fullFinish.apply() + 同步 finishTransition(wct)
    Note over C: 先应用 wct 再结束转场：其他桌面永不唤醒，当前桌面永不退后台
    R->>D: onFinishCompleted(): 同 VSYNC 内重申 Home layer=30000 与平铺矩阵
```

### 2. 概览内切换桌面 / 跨桌面拖拽 / 退出流程

- **切换桌面（点击顶部条卡片 或 `Ctrl+←/→`）**：
  1. 统一顺序由 [DesktopTasksController.resolveUnifiedItemOrder()](file:///D:/android17/base_yesterday/libs/WindowManager/Shell/src/com/android/wm/shell/desktopmode/DesktopTasksController.kt#L1929) 唯一定义：`[Desk 1..N (按 deskPosition 升序), Fullscreen 1..M]`，与桌面态 `Ctrl+←/→` 共享同一数据源。
  2. `CustomDeskStageView` 用旧/新缩略图播放 230ms 左右滑入动画（动画期间清空挖洞，遮住底层切换过程）；
  3. 同时 WM Shell 的 `presentOverviewItem()` 用静默 `overviewPreviewTransitionHandler`（无默认缩放动画）隐藏旧桌面、显示并置顶新桌面于 Home 下方，施加平铺变换；
  4. 滑入动画结束瞬间，Launcher 重新挖出新桌面的圆角洞，底层已就绪的实时活窗口无缝接管！
- **跨桌面拖拽窗口（不退出 Recents）**：
  1. 仅允许 Freeform 桌面窗口拖拽（全屏应用直接禁止拖拽）；
  2. 起拖时通知 WM Shell 将该任务 leash `alpha = 0`，Launcher 显示该窗口的截图 Ghost 跟随指针并随上移平滑缩小；
  3. 松手落在目标桌面卡片 B 上时，调用 [moveTaskToDeskWithoutActivation()](file:///D:/android17/base_yesterday/libs/WindowManager/Shell/src/com/android/wm/shell/desktopmode/DesktopTasksController.kt#L1868)：仅做 `desksOrganizer.moveTaskToDesk` + 更新 `DesktopRepository`，**不激活桌面 B**，且通过 `DesktopOverviewPresentation.isOverviewSessionActive` 屏蔽 `DesktopTaskChangeListener` 与 `DesktopRemoteListener.onTaskAppearingInDesk`（防止原生逻辑自动关闭概览）；
  4. 当前舞台留在原桌面 A 并重排剩余窗口；后续切到桌面 B 时，新移入的窗口已在其内部，直接实时渲染。
- **退出并进入选中桌面/全屏应用（[commitAndExitOverview()](file:///D:/android17/base_yesterday/libs/WindowManager/Shell/src/com/android/wm/shell/desktopmode/DesktopTasksController.kt#L2435)）**：
  1. 恢复所有展示过任务的原始 `positionInParent`、单位矩阵、裁剪与圆角；
  2. 把 `RootHomeTask` layer 降回 `0`；
  3. 在同一份 WCT 里恢复 Home `forceTranslucent = false`、取消隐藏 `overviewHiddenTokens` 中的所有桌面/全屏任务，并合并 `addDeskActivationChanges`（或全屏任务 `reorder toTop`）启动正常前台转场。

---

## 五、本方案的工程难度与深坑复盘（Framework 视角）

这部分是整个项目真正耗时和最考验系统功底的地方，几乎每一个都跨越了 Launcher、WM Shell、WM Core 和 SurfaceFlinger 四个进程/层级：

| 难点 | 现象 | 底层根因 | 最终解法 |
|---|---|---|---|
| **1. `RecentsTransition` 中途动 WM 引发的连锁灾难** | 进入概览时高斯模糊消失数帧、窗口先跳原位再平铺、甚至**其他桌面的时钟/设置窗口闪到屏幕上** | `enterOverviewSession()` 在 `RecentsTransition` 未结束时就提交 `setForceTranslucent(home, true)`，触发 WM Core `performSurfacePlacement()`：① 把 `RootHomeTask` 重置回 layer 0（掉到 `RecentsTransition` 壁纸层下方 → 模糊消失）；② 还没隐藏其他桌面 → 瞬间把其他桌面唤醒；③ `presentOverviewItem()` 对已有动画 leash 的 Task 二次施加变换并起了冲突的 `TRANSIT_CHANGE` | 通过 `overviewDeferApplyUntilRecentsFinish` 延迟所有变更，全部挂入 [RecentsTransitionHandler.java](file:///D:/android17/base_yesterday/libs/WindowManager/Shell/src/com/android/wm/shell/recents/RecentsTransitionHandler.java#L1900-L2055) 的 `finishWct` + `mFinishTransaction` + `onFinishCompleted()` 一次原子交接 |
| **2. Launcher RenderThread 与 WM Shell 的 1 帧竞态** | 交接瞬间应用窗口还是被实心模糊遮住 1 帧 | `openOverview()` 刚 `invalidate()` 挖洞（新 buffer 还没画出来），同行调用 `finishRecentsAnimation` 就把 Home 提到了 layer 30000，旧的未挖洞 buffer 盖住应用 1 个 VSYNC | 在 [LauncherRecentsView.java](file:///d:/code/packages_apps_launcher3/quickstep/src/com/android/quickstep/views/LauncherRecentsView.java#L258-L279) 用 `ViewTreeObserver.registerFrameCommitCallback()` 等挖洞帧提交 SurfaceFlinger 后再结束转场 |
| **3. 首帧零缩放矩阵导致窗口闪灭 1 帧** | 按下 Recents 动画刚起时窗口消失 1 帧 | `TaskViewSimulator` 首帧未布局完时算出 `scale=0` 矩阵，SurfaceFlinger 报 `invalidTransform` 把 leash 置 `isVisible=0` 1 帧 | 在 [TaskViewSimulator.java](file:///d:/code/packages_apps_launcher3/quickstep/src/com/android/quickstep/util/TaskViewSimulator.java#L515-L525) 计算矩阵行列式，退化矩阵直接跳过不提交 |
| **4. `RootHomeTask` 天生 layer=0 导致点透** | 点击/拖拽舞台窗口时点到了真正的 App 里 | `TaskDisplayArea.assignRootTaskOrdering()` 强行将 Home 置底 `layer=0`，`InputDispatcher` 优先命中上层 Desk | 概览期间抬升 `RootHomeTask` leash 到 `layer=30000`；退出时复原 `0` |
| **5. `DragLayer` 坐标系偏移与手势抢断** | ① 挖洞整体下偏 30px、窗口竖向被压扁；② 向上拖窗口拖一半就断开回弹 | ① `DragLayer` 把根视图放在状态栏下方（`rootScreenY=30`），混用了 View 高度与屏幕高度；② `BaseDragLayer` 的 `TaskViewDismissTouchController` 在向上滑动时截获事件发 `ACTION_CANCEL` | ① 严格区分 `screenRect` 与 `localRect`（减 `rootScreenY`），统一以 `DeviceProfile` 全屏尺寸算缩放；② 在 `QuickstepLauncher.createTouchControllers()` 包装拦截器，自定义概览打开时屏蔽原生 Recents 手势控制器 |
| **6. 跨桌面移动触发原生自动退出 & 隐藏态残留** | 拖窗口到桌面 B 后直接退出 Recents；切到桌面 B 时刚移过去的窗口黑屏/不显示 | `DesktopRemoteListener.onTaskAppearingInDesk` → `RecentsViewUtils` 会调用 `moveToRestState()` 退回桌面；且隐藏桌面内新移入的子任务需要显式 unhide 并在首次 relayout 后重施变换 | 概览会话中在 WM Shell 和 Launcher 双端屏蔽 `onTaskAppearingInDesk` 自动退出；切换预览时显式 unhide 所有目标子 Task 并在 120ms 后补刷一次变换 |
| **7. 高斯模糊壁纸抓取失败（error -2）** | 模糊背景退化成纯色渐变 | `SurfaceFlinger` 对 `mirrorWallpaperSurface` 直接调用 `captureLayers` 会报 `invalid or removed parent` | 创建临时 `SurfaceControl` 作为父容器 `reparent` 并同步 `apply(true)` 后再 `captureLayers`，取图完成后及时释放 |

---

## 六、关键文件索引

### Launcher3（`d:\code\packages_apps_launcher3`）
- [CustomRecentsRootView.kt](file:///d:/code/packages_apps_launcher3/quickstep/src/com/android/quickstep/views/customrecents/CustomRecentsRootView.kt) — 总协调器（状态机、入场预热、切换、拖拽 Ghost、键盘/任务栈同步）
- [CustomRecentsBackdropView.kt](file:///d:/code/packages_apps_launcher3/quickstep/src/com/android/quickstep/views/customrecents/CustomRecentsBackdropView.kt) — 实时壁纸抓取、GPU 高斯模糊与 `clipOutPath` 精准挖洞
- [CustomRecentsModels.kt](file:///d:/code/packages_apps_launcher3/quickstep/src/com/android/quickstep/views/customrecents/CustomRecentsModels.kt) — 舞台坐标计算与 AOSP 平铺布局复用
- [CustomDeskStripView.kt](file:///d:/code/packages_apps_launcher3/quickstep/src/com/android/quickstep/views/customrecents/CustomDeskStripView.kt) / [CustomDeskCardView.kt](file:///d:/code/packages_apps_launcher3/quickstep/src/com/android/quickstep/views/customrecents/CustomDeskCardView.kt) — 顶部桌面/全屏列表条与卡片
- [CustomDeskStageView.kt](file:///d:/code/packages_apps_launcher3/quickstep/src/com/android/quickstep/views/customrecents/CustomDeskStageView.kt) — 单桌面舞台、左右滑入转场与拖拽交互
- [CustomRecentsProxy.kt](file:///d:/code/packages_apps_launcher3/quickstep/src/com/android/quickstep/views/customrecents/CustomRecentsProxy.kt) — `FDE_RECENTS` 私有 Binder 客户端
- [LauncherRecentsView.java](file:///d:/code/packages_apps_launcher3/quickstep/src/com/android/quickstep/views/LauncherRecentsView.java) — 宿主入场进度转发与帧提交同步交接

### SystemUI / WM Shell（`D:\android17\base_yesterday`）
- [DesktopTasksController.kt](file:///D:/android17/base_yesterday/libs/WindowManager/Shell/src/com/android/wm/shell/desktopmode/DesktopTasksController.kt) — 统一排序、概览会话管理、Surface 变换、Home 提层、跨桌面不激活移动
- [DesktopOverviewPresentation.kt](file:///D:/android17/base_yesterday/libs/WindowManager/Shell/src/com/android/wm/shell/desktopmode/DesktopOverviewPresentation.kt) — 会话共享状态与 `RecentsTransitionHandler` 原子交接钩子
- [RecentsTransitionHandler.java](file:///D:/android17/base_yesterday/libs/WindowManager/Shell/src/com/android/wm/shell/recents/RecentsTransitionHandler.java) — 结束 Recents 转场时原子合并 WCT 与 `mFinishTransaction`
- [RecentsOverviewBinder.kt](file:///D:/android17/base_yesterday/libs/WindowManager/Shell/src/com/android/wm/shell/desktopmode/RecentsOverviewBinder.kt) — `FDE_RECENTS` Binder 服务端
- [DesktopTaskChangeListener.kt](file:///D:/android17/base_yesterday/libs/WindowManager/Shell/src/com/android/wm/shell/desktopmode/DesktopTaskChangeListener.kt) / [DesktopRemoteListener.kt](file:///D:/android17/base_yesterday/libs/WindowManager/Shell/src/com/android/wm/shell/desktopmode/DesktopRemoteListener.kt) — 概览会话期间的桌面记账与防自动退出保护
