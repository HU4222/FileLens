# 动效标准 v2（曲线封闭集 / 时长角色 / 可打断 / 时间反演）

> 本文件是动效的唯一标准。代码与本文冲突时以本文为准；要改本文，得说明为什么现有的 4 条曲线不够。

## 一、曲线：封闭集 4 条

| 曲线 | 用途 | 规则 |
|---|---|---|
| `Ease.apple` | **转场与入场**（PAGE / ENTER / SHEET / ITEM） | iOS 系统转场 bezier `cubic-bezier(0.1878,0.0023,0.5399,0.9629)` |
| `Ease.softOut` | **常规状态变化**（INDICATOR / FADE / PRESS / REFRESH） | `cubic-bezier(0.22,0.9,0.3,1)`，前快后慢 |
| `Ease.linear` | **仅限跟手**（拖拽直连手指、进度条/进度环、需要线性时钟的分段编排） | 跟手不许有缓动，否则"黏手" |
| `Ease.mirror(f)` | **所有反向动画**：`g(x) = 1 - f(1 - x)` | 不许手写 softIn / appleIn，不许自己挑"看起来像"的 |
| `Ease.inOut` | **容器形变 / 二级页展开** | `cubic-bezier(0.42,0,0.58,1)`，两端慢、中段快；`apple` 前快后慢，**不适用于容器形变** |

**已废弃**（`@Deprecated`，引用数已清空为 0）：`outCubic` / `inCubic` / `inOutSoft` / `inOutCubic` / `outExpo`。

**禁止**：新增任何 easing 函数（先改本文）；`Ease.linear` 用于非跟手/非时钟场景；反向动画不用 `Ease.mirror`。

**spring 保留**：`Motion.spring` / `springApprox` / `PAGE_STIFFNESS`，damping = 1.0，**绝不过冲**。甩动/松手回位必须有物理感，不并入曲线集。

## 二、时长：8 个角色常量（不合并）

| 角色 | 常量 | 时长 | 曲线 | 反向曲线 | 代码位置 |
|---|---|---|---|---|---|
| 页签切换 | `PAGE` | 350 | apple | mirror(apple) | `SwipePager.kt:78`（settleTo）、`:246`、`:271`（同页回弹） |
| 内容入场 | `ENTER` | 300 | apple | mirror(apple) | `Motion.kt:374`（`Motion.enter`）、`Motion.kt:400`（`exit` 用 mirror(softOut)） |
| 列表项入场 | `ITEM` | 240 | apple | mirror(apple) | `SearchPage.kt:356/368/776`、`AlbumReviewPage.kt:594` |
| 二级页形变 | `SHEET` | 260 | apple | mirror(apple) | `ContainerTransform.kt:59`（ProgressAnim）、`Dialogs.kt:119`、`TransferPage.kt:1198` |
| 指示器 | `INDICATOR` | 220 | softOut | mirror(softOut) | `TabBar.kt:127` |
| 淡出 | `FADE` | 180 | softOut | mirror(softOut) | `TransferPage.kt:603`（进）/`:640`（出，mirror）、`:1197/:1206`、`Insets.kt:71` |
| 按压 | `PRESS` | 150 | softOut | mirror(softOut) | `Motion.kt:418/431`、`TabBar.kt:273`、`TransferPage.kt:578/588` |
| 刷新回位 | `REFRESH` | 260 | softOut | mirror(softOut) | `OverviewPage.kt:161`、`TransferPage.kt:613/649`（小球编排，见下） |
| 拖拽跟手 | —（0） | — | linear | — | `SwipePager.onTouchEvent`：`scrollX` 直连手指；`TransferPage.kt:613/649` 外层线性时钟 |
| 甩动回位 | `PAGE_STIFFNESS` | — | spring d=1.0 | — | `Motion.spring` / `AnimRect`（k=1600, c=80 → ζ=1.0，300ms 收敛，零过冲） |

**两处例外（已确认合理，写在这里备查）**
1. `TreemapView.kt:336` 与 `OverviewPage.kt:279` 用 `PAGE` 时长 + `softOut`：它们动的是数值/树图，不是转场，属"常规状态变化"，曲线对；只是借用 PAGE 的长度。
2. `TransferPage.kt:613/649` 用 `Ease.linear`：外层是**线性时钟**（`elapsed = t * durMs`，再按每个小球 25/35ms 错峰 + `ballEase` 单独缓动），线性的意义是"不做二次缓动"，与跟手同类。

## 三、可打断：`Motion.ProgressAnim`

`progress`（0..1）是唯一真值，正向/反向都只是往 0 或 1 走。

- 打断：从当前 `progress` 出发，时长 = `durationMs × |Δprogress|`（展开到 40% 再返回 = 0.4×时长，不重播、不重置端点）
- 反向：`Ease.mirror(正向)`
- `snapTo(t)`：budget OFF / 收尾落位

已接入：`ContainerTransform`（二级页形变）。

`SwipePager.settleTo` **未替换**：它按松手速度算时长（240~380ms），且已能"拖到一半松手再从当前位置续"（`onTouchEvent` 里 cancel + 接管 `scrollX`）。
套 `ProgressAnim` 会改成"固定时长 × 距离"，手感会变，且无法在本轮用真机验证 —— 先把行为对齐（已满足），替换放到有真机的一轮。

## 四、硬约束脚本

`tools/check_motion.sh`：

```bash
bash tools/check_motion.sh
```

- 裸数字时长（`tween(数字`）→ 失败
- 已废弃曲线（`Ease::inCubic` 等）→ 失败
- 曲线全集不在 {apple, softOut, linear, mirror} → 失败

构建前跑一次，非零退出不许提交。
