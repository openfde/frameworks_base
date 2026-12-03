# Phase 1：split caption 模型（18 + 真实 statusbar 30）

## 设计

把标题栏的上半部分当成"状态栏"：

```
窗口顶部
┌───────────────────────────┐  ← y=0
│  caption 的 statusbar 部分 │  30px：由应用自己预留（读资源 / 读 insets）
├───────────────────────────┤  ← y=30
│  caption 剩余部分          │  18px：由框架预留（48 − 30）
├───────────────────────────┤  ← y=48 = 标题栏底部 = 应用内容起点
│                            │
│        应用内容             │
```

三条规则：

1. **框架预留** `captionTop − statusBarTop`（48 − 30 = 18），由 `DesktopModeCompatUtils#getCaptionReservedTop()` 计算，**不写死**；
2. **`status_bar_height` 返回真实值 30**（`ResourcesImpl` 不再替换；替换逻辑只在 `desktop_caption_inset_split=false` 的旧模型里生效）；
3. **给应用注入真实 `statusBars = 30`**（两张 map + `getStableInsets()`），因为 `InsetsPolicy` 在浮动窗口里把 statusBars 丢弃了；同时 **caption inset 对应用隐藏**（`getInsetsIgnoringVisibility(systemBars())` → 0），避免应用再按 48 留一份。

补充：split 模式下 `DecorView` **不再消费 `statusBars`**（否则非 e2e 应用会被框架多留 30），只预留 18；应用自己的 30 由它自己加。

## 开关

| 属性 | 默认 | 含义 |
|---|---|---|
| `persist.wm.debug.desktop_caption_inset_split` | **true** | true = Phase 1（18 + 真实 30）；false = 旧模型（整条 48 + 资源 1px + 不注入 statusBars）|
| `persist.wm.debug.desktop_caption_inset_target` | true | swipe-back 容器的宿主视图修复 |
| `persist.wm.debug.desktop_caption_inset_listener` | true | DecorView listener 顶掉装饰处理时补跑 |
| `persist.wm.debug.desktop_caption_inset_framework_only` | true | caption inset 对应用隐藏 |
| `persist.wm.debug.desktop_zero_status_bar_height` | true | 旧模型下是否替换资源 |
| `persist.wm.debug.desktop_status_bar_height_replacement` | 1 | 旧模型下资源替换值 |

改属性后重启应用即可（都是"用时读"）。

## 每个 case 在 Phase 1 的期望值

| demo case | 应用自己留 B | Phase 1 `headerTop` | 说明 |
|---|---|---|---|
| 1 基线（什么都不做）| 0 | **18** | 30px 偏短 → 需要 Phase 2 |
| 2 读资源占位 30 | 30 | **48** ✓ | |
| 3 swipe-back | 0 | **18** → 需要 Phase 2 | margin 修复后只保证 18 不丢 |
| 4 透明 caption | 0 | 18 → Phase 2 | |
| 5 E2E 不处理 | 0 | 18 → Phase 2 | |
| 6 旧沉浸 flag | 0 | 18 → Phase 2 | |
| 7 `LAYOUT_NO_LIMITS` | 0 | 18 → Phase 2 | |
| 8 `TRANSLUCENT_STATUS` | 0 | 18 → Phase 2 | |
| 9 真全屏 | 0 | 0 ✓ | 无 caption，不参与 |
| 10 DecorView listener 丢弃 | 0 | 18 → Phase 2 | |
| 11 DecorView listener 自 pad 30 | 30 | **48** ✓ | |
| 12 DecorView listener 原样返回 | 0 | 18 → Phase 2 | |
| 13 `getInsetsIgnoringVisibility(systemBars)` | 30 | **48** ✓ | 注入的 statusBars 生效 |
| 14 `getInsets(systemBars)` | 30 | **48** ✓ | |
| 15 `getStableInsets()` | 30 | **48** ✓ | |
| 16 `getWindowVisibleDisplayFrame()` | 30 | **48** ✓ | |
| 17 `WindowMetrics` insets | 30 | **48** ✓ | |
| 18 写死 margin 44dp | 44 | 62 | Phase 2 减到 4 |
| 19 写死 40dp 色带 | 40 | 58 | Phase 2 减到 8 |
| 20 写死 padding 31dp | 31 | 49 | Phase 2 减到 17 |
| 21 `fitsSystemWindows(true)` | 30（框架 pad）| **48** ✓ | |
| 22 嵌套 DecorView | 0 | 18 → Phase 2 | 只根 decor 预留 |
| 23 启动时缓存资源 30 | 30 | **48** ✓ | 缓存无害（新模型的最大收益）|

**Phase 1 覆盖**：2、11、13~17、21、23（所有"自己会留 30"的应用，也就是日志里那 20 个应用的大多数）。
**留给 Phase 2**：1、3~8、10、12、22（完全不参与/丢弃型，18px 偏短）以及 18~20（写死型，偏多）。

## 为什么这比"整条 48 + 资源 1px"好

| 维度 | 旧模型 | Phase 1 |
|---|---|---|
| `status_bar_height` | 说谎（30 → 1px） | 真实 30 |
| 首启缓存 | 必须在 `mode=1` 也替换，launcher 会被读到 1px | 任何时刻读都是 30，缓存无害 |
| "0 当非法值"（腾讯新闻/QQ/头条）| 靠 1px 绕开 | 30 合法，天然不触发 |
| 顶部观感 | 48 全部是标题栏 | 30 当状态栏 + 18 是标题栏剩余，接近手机 |

## 验证方法

```bash
adb shell setprop log.tag.DesktopInsets DEBUG
adb logcat -s DesktopInsets
```

一条日志就能看出模型是否生效：

```
vri: ... caption=(48/0) statusBars=(30/30) stable=(30)   ← published 48，appSees caption 0 + statusBars 30
decor: ... consumed=Insets{top=18}                        ← 框架只预留 18
tree: ... headerTop=18                                    ← 应用自己没留白（Phase 2 要推下来）
```

## 风险（Phase 1 已知、可接受）

1. **不参与 insets 的应用会短 30px**（见上表）——这是 Phase 2 要解决的，不是 Phase 1 的缺陷；
2. **写死 44/40/31 的应用会偏多 14/10/1px**——Phase 2 一并处理；
3. `getWindowVisibleDisplayFrame().top` 从 0 变成 30：用它定位弹窗的应用会整体下移，与手机一致，但需要在 demo 的 `content_frame` case 确认；
4. 系统应用（uid < 10000）仍走原路径，caption 对它们可见。
