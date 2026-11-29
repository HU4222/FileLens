# FileLens 设计系统（DESIGN-SYSTEM）

版本：1.0　日期：2026-11-29
目标：把现在散在各页面里的颜色、圆角、间距、动效收成**三层结构**，以后写新页面只调组件，不再手写样式。

---

## 一、先回答一个问题：要不要"重绘"

**不重绘，做收敛。** 三个理由：

1. **规模**：`ui/` 已经 14,262 行，22 个页面。重绘等于把已验收的 60 项回归全部作废。
2. **历史**：1.3.2 的两次事故（"看起来 1.3.2、实际缺两块"）都源于推倒重来。这条已经写进项目红线。
3. **基础已经在了**：
   - `Theme.kt`（176 行）：bg / panel / panelSoft / panelSunken / text / muted / line / brand / danger / ok / warn / scrim，亮暗两套
   - `Motion.kt`（282 行）：自研 `cubic-bezier(0.22, 0.9, 0.3, 1)`，时长常量集中
   - `GlassDrawable.kt`：伪玻璃
   - `Draw.kt` / `Breakpoints.kt`：绘制与断点

缺的不是"重画"，是**把这些东西变成可调用的 API**，并且把还散落在页面里的数字收回来。

---

## 二、三层结构（硬规则）

```
Token（唯一数值来源）  →  Component（可调用）  →  Page（只组装）
  颜色 / 字号 / 间距         卡片 按钮 行 弹层        不许出现裸数值
  圆角 / 阴影 / 时长         空态 分段 提示
```

**铁律**：页面文件里**不许**出现 `0xFF...` 颜色字面量、`dp(13f)` 这类魔法数、`200L` 这类时长。全部从 `Ui.*` 取。评审时 grep 一遍就能查。

---

## 三、Token 规范

### 3.1 间距（4pt 网格）

| Token | 值 | 用途 |
|---|---|---|
| `space.xs` | 4dp | 图标与文字之间 |
| `space.s` | 8dp | 行内元素 |
| `space.m` | 12dp | 卡片内间距 |
| `space.l` | 18dp | 页面左右留白（沿用现有取值，与卡片圆角呼应） |
| `space.xl` | 24dp | 区块之间 |
| `space.xxl` | 36dp | 大区块 |

### 3.2 圆角（同心）

| Token | 值 | 用途 |
|---|---|---|
| `radius.s` | 10dp | 小标签、chip |
| `radius.m` | 14dp | 输入框、缩略图 |
| `radius.l` | 18dp | **卡片默认** |
| `radius.xl` | 28dp | 弹层、大面板 |

**同心规则**：内层圆角 = 外层圆角 − 内边距。外层 18、内边距 12 → 内层用 6。不遵守会看起来"套歪"。

### 3.3 字号阶梯

| Token | 字号 / 字重 | 用途 |
|---|---|---|
| `type.display` | 28 / 700 | 数字大标题 |
| `type.title` | 20 / 600 | 页面主标题 |
| `type.headline` | 17 / 600 | 卡片标题 |
| `type.body` | 15 / 400 | 正文（行高 1.45） |
| `type.caption` | 13 / 400 | 次要说明 |
| `type.mono` | 15 / 400 等宽 | 数字、路径 |

### 3.4 阴影（Apple 的关键，不是 Material elevation）

Material 的 elevation 是**一层硬阴影**，看起来"贴纸"。Apple 是**两层软阴影**：

```
shadow.rest  = 0 1px 2px rgba(0,0,0,.04) + 0 6px 16px rgba(0,0,0,.06)
shadow.float = 0 2px 6px rgba(0,0,0,.06) + 0 12px 32px rgba(0,0,0,.10)
```

深色主题下阴影几乎不可见，改用**顶部 1px 亮边 + 半透明描边**制造分层。

### 3.5 颜色

沿用 `Theme.kt` 现有语义 token，**不再新增颜色**。新增语义只允许加别名（如 `color.cardBg = panel`），不许加新色值。

---

## 四、动效规范（这是"像苹果"的核心）

### 4.1 一条曲线，六个时长

曲线只有一条：`Motion.Ease.softOut`（cubic-bezier(0.22, 0.9, 0.3, 1)）。现有 `MotionDurations` 已定：

| 语义 | 时长 | 动作 |
|---|---|---|
| `PRESS` | 130ms | 按下缩放 0.97 |
| `FADE` | 160ms | 透明度变化 |
| `ITEM` | 200ms | 列表项出现 |
| `SHEET` | 220ms | 底部弹层上滑 |
| `INDICATOR` | 180ms | 胶囊导航指示器位移 |
| `PAGE` | 280ms | 页面切换 |

**入场只做两件事**：透明度 0→1 + 位移 8dp→0。不做旋转、不做缩放弹跳。

### 4.2 苹果感的来源，不是"更多动画"，是这四条

1. **跟随手指**：手势驱动的位移必须实时跟手，松手后才用动画补齐（`SHEET` 时长）。
2. **连贯**：同一个元素在转场前后保持位置连续（如胶囊导航指示器不重置）。
3. **克制**：一屏内同时动的元素不超过 3 个。
4. **可打断**：动画进行中新操作要能立即接管，不许排队。

### 4.3 明确禁止

| 禁止 | 原因 |
|---|---|
| **常驻无限动画**（呼吸灯、脉冲点） | `uiautomator dump` 永远等不到界面静止，自动化会连续超时（实测连续 4 次） |
| **真模糊**（RenderEffect 对背景） | 已由 D-02 否决：每次 +100~200ms、+8MB，滚动中无法实时 |
| 入场超过 400ms | 感知上变"慢" |
| 弹跳/回弹曲线 | 除手势释放外不用 spring；Android View 体系没有原生 spring |
| 同屏 4 个以上元素错峰入场 | 节奏变吵 |

### 4.4 无障碍

所有动效读 `Settings.Global.ANIMATOR_DURATION_SCALE`，为 0 时**直接落终态**（不做动画）。这不是"可选优化"，是硬要求——测试和部分用户会关掉。

---

## 五、组件清单（这就是"以后调用即可"）

统一入口 `Ui.kt`，签名保持简单：

```kotlin
Ui.card(container) { content }                 // 卡片：统一圆角+阴影+内边距
Ui.row(title, subtitle, right) { }             // 列表行：高度/分隔线/点击反馈统一
Ui.button(text, style = Primary) { }           // 主按钮 / 次按钮 / 危险按钮
Ui.chip(text, selected) { }
Ui.sheet(title) { content }                    // 底部弹层：跟手 + 遮罩
Ui.empty(icon, text, action)                   // 空态：一句话 + 一个动作
Ui.section(title, action) { }                  // 区块标题 + 右侧动作
Ui.toast(text)                                 // 轻提示
Ui.segment(items, selectedIndex) { }           // 分段控件
Ui.divider()
```

动效入口：

```kotlin
Motion.enter(view)                 // 入场：fade + 8dp 上移
Motion.exit(view)
Motion.pressable(view)             // 按下 0.97，松手回弹
Motion.stagger(views, ITEM)        // 列表错峰，最多 6 个
Motion.slideSheet(view, fraction)  // 手势跟手
```

**组件只吃 Token，不吃业务参数**。要改样式改 Token，不动页面。

---

## 六、迁移顺序（低风险 → 高风险）

| 阶段 | 内容 | 风险 | 可否回退 |
|---|---|---|---|
| 1 | 补 Token（间距/圆角/字号/阴影）+ `Ui.kt` 骨架 + 组件画廊页 | 无（纯新增） | 直接删文件 |
| 2 | 迁 `SettingsPage` / `MemoryPage` / `AiChatPage`（后两个还是新的） | 低（原生控件，改样式不改逻辑） | 单文件回退 |
| 3 | 迁 `CleanPage` / `SearchPage` / `CategoryPage` 的卡片与列表 | 中（有交互状态） | 单页回退 |
| 4 | 迁 `OverviewPage` / `TreePage` / `TreemapView` 的绘制层 | 高（Canvas 自绘，60 项回归覆盖密集） | 需重跑回归 |
| 5 | 迁 `TransferPage`（网页端不在此列，只改 App 侧外壳） | 中 | 单页回退 |

**每迁一页，只跑该页相关回归项**，不跑全量。全量留到发布前。

---

## 七、验收一个页面"迁对了"的四个条件

1. 该页 `grep` 不到颜色字面量、`dp(` 魔法数、裸时长
2. 该页所有可点元素按下都有 130ms 反馈
3. 进/出该页有统一的 280ms 转场，且能被快速连续操作打断
4. 关掉系统动画后，页面仍能正常显示（直接落终态）

---

## 八、不做的事

- 不做 Compose 重写（会引入大量依赖与重构面）
- 不做 Material 3 全套（与现有观感冲突）
- 不做真模糊（D-02）
- 不做常驻动画（自动化会挂）
- 不为了"统一"去改页面业务逻辑
