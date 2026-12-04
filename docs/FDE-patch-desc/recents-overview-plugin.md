# Recents 概览插件：shell 侧呈现能力

> 项目：OpenFDE Android（AOSP 17 fork）
> 仓库：`base`（framework/base，含 SystemUI / wm-shell / services）
> 配套：launcher `RecentsPlugin` 宿主 + `taskplugin` 的 `RecentsOverlay`
> 状态：已实现；需要重编 SystemUI + framework 后生效。
>
> 构建注意：`DesktopOverviewPresentation.kt`、`RecentsOverviewBinder.kt` 是新增文件，必须同步到
> 构建树（已随提交 `a66ba8e892ab` 入库；`src/**/*.kt` 是 glob，不需要改 Android.bp）。
> 如果只在旧提交上编译，会看到 `unresolved reference 'DesktopOverviewPresentation'` /
> `'RecentsOverviewBinder'`。

## 1. 提供的能力

launcher 插件在概览里要显示真实窗口，但只有 shell 能移动任务 surface。新增一个**私有 binder**
`FDE_RECENTS`（不扩展 `IDesktopMode`，避免 launcher 自带 AIDL 与旧 SystemUI 不兼容）。它通过
`ShellController.addExternalInterface()` 注入 launcher 的初始化 Bundle（key 也是 `FDE_RECENTS`），
和 `IDesktopMode` 走同一条下发通道，不需要 launcher 去读 `ServiceManager`（避免 SELinux service
label 与 hidden API 问题）。

| 事务 | 方法 | 说明 |
|---|---|---|
| `showTaskInOverview` | `boolean showTaskInOverview(int taskId, Rect bounds)` | 把任务 surface 平移/缩放到 `bounds`；全屏任务保持 fullscreen 归属；desk 窗口同样可呈现 |
| `restoreTaskFromOverview` | `void restoreTaskFromOverview(int taskId)` | 把 surface 还原为 identity（位置 0,0、scale 1） |
| `moveTaskToDeskWithoutActivation` | `boolean moveTaskToDeskWithoutActivation(int taskId, int deskId)` | 移动窗口到目标 desk 但不激活该 desk，概览不退出 |
| `getFrontTaskId` | `int` | 最近移动到前台的真实窗口 taskId（launcher 用来选来源卡） |
| `getFrontDeskId` | `int` | 该窗口所属 desk；独立全屏窗口为 -1 |
| `getActiveDeskId` | `int getActiveDeskId(int displayId)` | 当前激活 desk（空桌面/launcher 焦点时的来源兜底） |

另有 `ITaskSwitchService.isOverviewVisible(displayId)`：概览可见时 PhoneWindowManager 不再消费
`Ctrl+←/→`，把按键交给 launcher 插件切卡。

## 2. 改动文件

| 文件 | 改动 |
|---|---|
| `libs/WindowManager/Shell/src/com/android/wm/shell/desktopmode/RecentsOverviewBinder.kt` | 新增 binder（`ExternalInterfaceBinder` + 原始 Parcel 事务，与 launcher `RecentsOverviewProxy` 常量一一对应） |
| `.../desktopmode/DesktopOverviewPresentation.kt` | 记录 presented task 集合、前台 task/desk |
| `.../desktopmode/DesktopTasksController.kt` | 新增上述能力；`onInit` 注册 `FDE_RECENTS`；`onTaskInfoChanged` 重新应用呈现；presented 时拒绝 `moveTaskToDesk` |
| `.../desktopmode/DesktopTaskChangeListener.kt` | presented task 跳过 desk 簿记；`onTaskMovingToFront` 记录前台窗口/desk |
| `.../ShellTaskOrganizer.java` | 新增 `getTaskLeash(taskId)` |
| `core/java/com/android/internal/policy/ITaskSwitchService.aidl` | 新增 `isOverviewVisible` |
| `services/core/java/com/android/server/policy/PhoneWindowManager.java` | 概览可见时放行 Ctrl+方向键 |

## 3. 关键行为

### 3.1 呈现不改变归属

`showTaskInOverview` 只对 task leash 做 `setPosition` + `setMatrix`，任务仍是原来的
fullscreen/desk 窗口。`DesktopOverviewPresentation.markPresented(taskId)` 让
`DesktopTaskChangeListener` 忽略这次“bounds 变化”，否则 desk 簿记会把呈现当成“窗口被移进 desk”
并把任务变成 freeform 桌面窗口。

### 3.2 移动后仍然实时

`moveTaskToDeskWithoutActivation` 走 `DesksTransitionObserver` 的 `AddTaskToDesk`，保持原 bounds，
不激活目标 desk。launcher 收到 move 结果后重新拉任务列表，`showTaskInOverview` 用新的 task leash
重新呈现，所以目标 desk 卡片里仍是实时窗口，而不是定格快照。

### 3.3 键盘

`PhoneWindowManager` 在 Ctrl+←/→ 分支先查询 `isOverviewVisible`：

- 概览可见：不消费按键，事件落到 launcher 的插件 view（`repeatCount==0` 才切卡，到头不循环）；
- 概览不可见：保持原有 desk/全屏环形切换。

## 4. 调试

```bash
# launcher 是否拿到 binder
adb logcat -s RecentsOverviewProxy RecentsPluginHost ShellDesktopMode

# 触发一次呈现
adb shell dumpsys activity service SystemUIService WMShell desktopmode moveTaskOutOfDesk <taskId>
adb shell input keyevent 187
# 期望日志：
#   RecentsOverviewProxy: shell overview binder: android.os.BinderProxy@...
#   RecentsPluginHost: presentation from plugin: {41=Rect(...)}
#   RecentsOverviewBinder: showTaskInOverview task=41 bounds=... -> true
```

## 5. 已知限制

1. presented task 的输入由 launcher 窗口覆盖（launcher 在上层）；若某些机型上 task surface
   的 input region 抢到触摸，需要再调 `setInputWindowInfo`/`setTouchableRegion`。
2. `restoreTaskFromOverview` 只还原 transform，不处理任务在呈现期间被关闭的情况（leash 为空时
   直接返回）。
3. 仅主显示器：launcher 只在 `Display.DEFAULT_DISPLAY` 承载插件。
