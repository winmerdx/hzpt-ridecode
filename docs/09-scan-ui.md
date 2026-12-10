---
project: hzpt-ridecode
created: 2026-12-07
updated: 2026-12-09
status: active
summary: 「方法扫描」弹窗的界面规格：文案全文、状态流转、关闭语义（1.0.0：关掉回到模块设置面板）、颜色/尺寸、失败原因映射、真机截图位
env: Windows 11 / JDK 21 / LSPosed API 102 / 无 Gradle 构建 / 纯代码自绘（零宿主资源 id）
---

# 09 · 扫描弹窗界面规格

> **版本注记（1.0.0）**：本文写于 1.5.0，示意里的「11 项」是当时的目标表规模；
> 正式版删掉四条实验层与双码页哨兵项后是 **6 项**（文案里的数字随项数变化，版式不变）。
> 删除原因见 `12-cleanup.md` / `13-drop-t1c.md`。
> **1.0.0 唯一的行为变化**：从「模块设置」面板点进来的那次，关闭弹窗后**回到面板**
> （以前是掉回宿主设置页），见 §2.1。
（v1.5.0）

> 代码：`src\java\com\hzpt\ridecode\ScanDialog.java`（视图 + 状态机）、
> `ScanRunner.java`（扫描流）、`ModulePrefs.java`（开关）、`ScanReport.java`（原因码）。
> 触发与门控的完整时序见 `01-architecture.md` §8。

## 1. 为什么重做

用户对 v1.4.0 那个弹窗的原话：

> 「方法扫描信息比较多，对于用户来说他只要看到在扫描，一条一条在过，不刷屏、扫描结束列举出
> 没过的项目以及可能的原因，如果全部通过提示全部方法扫描都通过，版面做稍微好看一点。」

拆成四条可验收的要求：

| 要求 | v1.4.0（纯文本 AlertDialog） | v1.5.0 |
| --- | --- | --- |
| 扫描中「一条一条在过」 | 没有过程，只有一大坨结果 | 大号 `正在检查 i / N` + 当前项名字 + 进度条，每项 60~90ms |
| 不刷屏 | 当时 11 项 × 3 行全列出来 | 扫描中只显示 1 行进度；结束时**通过的项一个不列**（v1.7.0 起总项数 = **7**） |
| 只列没过的 + 可能原因 | 有状态词，但没有「人话原因」和建议 | 每项 `❌ 检查项名` / `缩进原因` / `缩进建议` |
| 全部通过一句话 | 一堆 ✅ 行，用户还得自己数 | 大号 `✅ 全部方法扫描通过` + `N/N 项 · 用时 xxms` |
| 版面 | 系统默认 AlertDialog | 圆角 16dp 卡片、自绘进度条、深浅色自适应（v1.7.1 起**无顶部色条**） |

## 2. 状态机

```
                          ScanDialog.show(activity)
                          （或启动时自动触发 → ShowTask 存活校验后 show）
                                      │
                                      ▼
        ┌──────────────────────────────────────────────────────────┐
        │ SCANNING（扫描中 · 一条一条在过）                        │
        │                                                          │
        │   方法扫描                                                │
        │   模块 1.7.1 · LSPosed API 102                            │
        │   ───────────────────────────────────────────────         │
        │   正在检查 3 / 7                      ← 20sp 加粗          │
        │   CarYardsActivity#onEventMainThread  ← 14sp 灰，单行省略   │
        │   ▬▬▬▬▬▬▬▬▬▬▬░░░░░░░░░░░░░░░░░░░░          ← 自绘 6dp       │
        │                                                          │
        │                            [重新扫描(置灰)] [关闭]        │
        └───────────────┬──────────────────────────┬───────────────┘
                        │ onFinish(allPassed)      │ onFinish(failed > 0)
                        ▼                          ▼
   ┌────────────────────────────────┐  ┌──────────────────────────────────────┐
   │ DONE_PASS（标题 = 绿）           │  │ DONE_FAIL（标题 = 橙）                 │
   │                                │  │                                      │
   │ ✅ 全部方法扫描通过   20sp 加粗   │  │ 2 项未通过             20sp 加粗      │
   │ 6/6 项 · 用时 42ms     13sp 灰   │  │ 5/6 项 · 用时 58ms      13sp 灰       │
   │ modern · API 102 · 目标         │  │ modern · API 102 · 目标               │
   │ 3.5.14(111)            12sp 灰   │  │ 3.5.14(111)             12sp 灰       │
   │                                │  │ ┌─ 失败项（可滚动，≤40% 屏高）──────┐ │
   │                                │  │ ❌ 跳过「信息已过期」事件退出       │ │
   │                                │  │    方法不存在：期望 CarYards        │ │
   │                                │  │    Activity#onEventMainThread(ib.z) │ │
   │                                │  │    → App 可能已更新（当前 3.5.14/   │ │
   │                                │  │      111）；若该页尚未进入过，重启   │ │
   │                                │  │      App 再试                      │ │
   │                                │  │ ───────────────────────────────    │ │
   │                                │  │ ❌ 1006 错误不再投递「过期」事件      │ │
   │                                │  │    挂钩失败：NoSuchMethodError…     │ │
   │                                │  │    → 框架侧拒绝（方法可能被内联/…）  │ │
   │                                │  │ └──────────────────────────────────┘ │
   │                                │  │ 另有 1 项可选未命中（不影响使用）▾    │
   │                                │  │   （点开展开：· 兄弟页：双码页…）     │
   │           [重新扫描] [关闭]      │  │                      [重新扫描] [关闭]│
   └──────────────┬─────────────────┘  └───────────────┬──────────────────────┘
                  │                                    │
                  └────────────「重新扫描」─────────────┘
                                      │
                                      ▼
                              回到 SCANNING（原地重跑，
                              不需要重启 App；旧一轮的回调被代数作废）
```

三个不变量：

1. **非阻塞**：`show()` 之后立即 return；扫描在 `hzpt-scan` daemon 线程，事件派发回主线程。
2. **`onFinish` 恰好一次**：`ScanRunner.Worker` 的 `finally` 是唯一出口，异常也走它 ——
   界面不会卡在进度条，也不会被两次结果覆盖。
3. **只有 `activity` 还活着才 show**：`Activity.onResume` + 1.2s 存活校验（见 §8）。

### 2.1 关闭语义（1.0.0）

弹窗只有一种「关闭」动作（关闭按钮 / 返回键 / 点外部），区别在**它上面还有没有一层**：

| 谁打开的 | 关掉之后 | 为什么 |
| --- | --- | --- |
| 冷启动自动弹（`maybeSchedule`） | 回到宿主页面（用户来时的那个页面） | 本来就没有别的层 |
| **「模块设置」面板点「重新扫描」** | **回到模块设置面板**，并刷新「最近扫描」一行 | 用户的反馈是「不应该直接关闭，要回到模块设置的窗口」 |

实现只有两行：`ScanDialog.show(activity, onDismissed)` 多带一个回调，
`Ui.onDialogDismissed()` 在清完 `sCurrent` / `ScanRunner.cancel()` 之后跑它一次
（回调自己包 try/catch，失败也不影响关闭）。面板**不 dismiss**，扫描窗只是叠在它上面 ——
两个 `Dialog` 同属宿主 Activity，上面那层消失就露出下面那层。

## 3. 界面文案全文（逐字，与 `ScanDialog.java` 里的字面量一致）

### 3.1 两个状态共用

```
方法扫描                                        ← 标题，18sp 加粗
模块 {BuildInfo.VERSION_NAME} · {HookApi.frameworkName()} API {HookApi.apiVersion()}
                                                ← 副标题，13sp，灰
                                               例：模块 1.5.0 · LSPosed API 102
[重新扫描]                                      ← 主按钮（蓝底白字圆角 12dp）
[关闭]                                          ← 次按钮（浅灰底深灰字）
```

### 3.2 扫描中（SCANNING）

```
正在检查 {i} / {N}                              ← 20sp 加粗；起手是「正在检查 0 / 0」
准备中…                                         ← 14sp 灰、单行省略；收到第一个 onItemStart 后
                                                  换成 {Target.shortSignature()}，例：
                                                  CarYardsActivity#onEventMainThread(ib.z)
[进度条]                                        ← 自绘 6dp；分数 = (i-1)/N → i/N
```

> 只有这三行 + 一条进度条。**全部项都不逐条列出**（1.5.0 当时是 11 项，v1.8.1 起 6 项）—— 这是「不刷屏」的硬要求。

### 3.3 扫描完成 · 全部通过（DONE_PASS）

```
✅ 全部方法扫描通过                             ← 20sp 加粗，绿色
{passed}/{total} 项 · 用时 {elapsed}ms          ← 13sp 灰
{backend} · API {api} · 目标 {verName}({verCode})  ← 12sp 灰
```

例外（不允许只报「通过」）：`ScanReport.primaryMissing()` 为真时（A/B 两层全落空）

```
⚠️ A/B 两层未命中                               ← 橙色，20sp 加粗
模块未生效：目标方法未找到，可能 App 已更新        ← 13sp 灰
```

### 3.4 扫描完成 · 有异常（DONE_FAIL）

```
{failed} 项未通过                               ← 20sp 加粗，橙色
{passed}/{total} 项 · 用时 {elapsed}ms          ← 13sp 灰
{backend} · API {api} · 目标 {verName}({verCode})  ← 12sp 灰

❌ {entry.title}                                ← 14sp，正文色
   {entry.reasonText()}                         ← 13sp 灰，左边距 16dp
   → {entry.advice}                             ← 12sp 橙色，左边距 16dp
   （每个失败项之间 12dp 间距；整块可滚动，最高 40% 屏高）
```

可选未命中折叠行：

```
另有 {n} 项可选未命中（不影响使用）▾            ← 13sp 灰，可点
（展开后每项一行：· {title}：{reasonText}         ← 12sp 灰，左边距 10dp）
（展开状态下箭头变 ▴，再点收回）
```

## 4. 颜色与尺寸规格

### 4.1 颜色（`ScanDialog.Palette`；夜间由 `Configuration.uiMode & UI_MODE_NIGHT_MASK` 决定）

| 用途 | 浅色 | 深色 | 备注 |
| --- | --- | --- | --- |
| 卡片背景 | `#FFFFFF` | `#1E2023` | 圆角 16dp |
| 主文字 | `#17181A` | `#ECEDEF` | |
| 次要文字 | `#7A7F87` | `#9AA0A8` | 副标题/原因/元信息 |
| 进度条轨道 | `#EBEDF0` | `#33373C` | |
| 状态色·扫描中 | `#2F80ED` | `#5B9BF3` | 进度条填充 |
| 状态色·全通过 | `#27AE60` | `#4CD07D` | 结果标题文字 |
| 状态色·有异常 | `#F2994A` | `#F0A85C` | 结果标题文字 + 建议行 |
| 主按钮 | `#2F80ED` / 字 `#FFFFFF` | `#3C7FE0` / 字 `#FFFFFF` | 圆角 12dp |
| 次按钮 | `#F1F3F5` / 字 `#4A5058` | `#2A2E33` / 字 `#B9BFC7` | 圆角 12dp |

### 4.2 尺寸

| 元素 | 值 | 实现 |
| --- | --- | --- |
| 卡片圆角 | 16dp | `GradientDrawable.setCornerRadius(dp(16))` |
| 卡片内边距 | 左右 20dp、上 16dp、下 16dp | `setPadding` |
| 标题 | 18sp 加粗 | `setTextSize(SP,18)` + `Typeface.BOLD` |
| 副标题 / 原因 / 元信息 | 13sp / 13sp / 12sp，灰 | 同上 |
| 进度大号文案 | 20sp 加粗 | |
| 当前项名字 | 14sp，`singleLine` + `TruncateAt.END` | 超长省略 |
| 失败项标题 / 建议 | 14sp 正文色 / 12sp 橙色 | 缩进 16dp |
| 进度条 | 高 6dp，两端圆头 | 自绘 `Bar`（`drawRoundRect`） |
| 行距 | 每行 +2dp | `setLineSpacing(dp(2), 1f)` |
| 失败列表最大高 | 屏高 40% | `MaxScroll.onMeasure` 夹住 |
| 弹窗宽度 | `min(屏宽 × 0.90, 420dp)`，下限 屏宽 × 0.90 | `window.setLayout` |
| 按钮内边距 | 水平 16dp、垂直 10dp | |

### 4.3 布局树

```
Dialog(window 背景透明, 宽 = min(0.9*屏宽, 420dp), 高 = WRAP_CONTENT)
└─ LinearLayout(vertical, background = 圆角 16dp 卡片)
   └─ LinearLayout(vertical, padding 20/16/20/16)   ← v1.7.1 起顶部没有 View 色条
      ├─ TextView                18sp  方法扫描
      ├─ TextView                13sp  模块 1.5.0 · LSPosed API 102
      ├─ LinearLayout[SCAN]            ← SCANNING 时 VISIBLE
      │  ├─ TextView             20sp  正在检查 i / N
      │  ├─ TextView             14sp  当前项签名（单行省略）
      │  └─ Bar                  6dp   自绘进度条
      ├─ LinearLayout[DONE]            ← 完成时 VISIBLE
      │  ├─ TextView             20sp  结果标题（✅/⚠️/N 项未通过）
      │  ├─ TextView             13sp  N/N 项 · 用时 xxms
      │  ├─ TextView             12sp  modern · API 102 · 目标 3.5.14(111)
      │  ├─ MaxScroll(≤40%)            ← 失败项列表（有才显示）
      │  ├─ TextView             13sp  另有 N 项可选未命中 ▾
      │  └─ LinearLayout            可选未命中明细（默认 GONE）
      └─ LinearLayout(horizontal, gravity=END, paddingTop 18)
         ├─ TextView 重新扫描（主按钮）
         └─ TextView 关闭（次按钮）
```

## 5. 失败原因 → 文案映射

原因码在 `ScanReport.REASON_*`，文案由 `ScanReport.Entry.reasonText()` / `.advice` 给出。

| 原因码 | 触发条件 | reasonText | advice |
| --- | --- | --- | --- |
| `REASON_CLASS_MISSING` | `Class.forName` 返回 null | `类不存在：CarYardsActivity`（短类名） | `App 可能已更新（当前 3.5.14/111），类可能改名/移除，请反馈版本号` |
| `REASON_METHOD_MISSING` | 同名方法有，但签名对不上 | `方法不存在：期望 CarYardsActivity#onEventMainThread(ib.z)` | `App 可能已更新（当前 …）；若该页尚未进入过，重启 App 再试` |
| `REASON_HOOK_FAILED` | 框架 `hookMethod` 抛异常或返回 0 | `挂钩失败：{异常简写}` | `框架侧拒绝挂钩（方法可能被内联/无法 deoptimize），重启 App 再试；仍失败请附日志` |
| `REASON_DISABLED` | `Targets` 里 `enabled=false` | `常量关闭（ENABLE_* = false）` | `本次构建刻意关闭，不是故障` |
| `REASON_OPTIONAL_MISS` | `optional=true` 且没找到 | `可选未命中：…` | `可选目标，按设计可以缺（不影响使用）`（**不计失败**，折叠成一行） |
| `REASON_SKIPPED` | 非主进程 / 按策略跳过 | `已跳过：{why}` | `非主进程，按设计不挂业务钩子` |
| `REASON_INTERNAL` | 反射/扫描过程抛异常 | `内部异常：{异常简写}` | `反射或框架内部异常，请附日志反馈` |

判定「算不算失败」只有一条：`Entry.isFailure()` = `!optional && (status==MISSING || status==ERROR)`。
所以**可选未命中、常量关闭都不会让弹窗变橙**，也不会把 `passed` 从 N 里扣掉。

## 6. 日志（弹窗关掉也能读全）

| 时机 | 行 | 用途 |
| --- | --- | --- |
| 每项结束 | `SCAN: ✅[T1-A] HOOKED A.event.expiry · 跳过「信息已过期」事件退出 · com.…CarYardsActivity#onEventMainThread(ib.z)` | 和 v1.3.0 的 `SCAN:` 行同格式（层号/状态词/签名都在） |
| 每项失败时追加 | ` ｜方法不存在：期望 CarYardsActivity#onEventMainThread(ib.z)` | 原因码进日志，便于远程诊断 |
| 每轮结束 | `SCAN: —— 本轮共 6 项，通过 5，未通过 1，可选未命中 0，常量关闭 0，用时 58ms` | 一行总账 |
| Bootstrap 那一轮 | 仍按行打完整 `report.toText()`（`SCAN:` 前缀） | 与旧版一致，`adb logcat -s HZPT` 可读全 |
| 扫描流 | `scan: 开始（gen=1 total=11 main=true）` / `scan: scan done: …` | 排「为什么没反应」 |
| 弹窗 | `dialog: 已安排 1200ms 后校验宿主存活并弹窗（attempt 1/3，宿主=…）` / `dialog: 已显示扫描弹窗（存活 1231ms，attempt 1/3）` | 排「没弹窗」 |

## 7. 触发与门控（摘要，详见 `01-architecture.md` §8）

| 场景 | 会不会弹 |
| --- | --- |
| 首次安装 / 模块版本变 / 目标 App versionCode 变 | 弹（且 `scanPopupEnabled` 为 true） |
| 上一轮扫描全部未命中（`lastScanEmpty=true`） | 每次启动都弹，直到修好 |
| `scanPopupEnabled=false` | 启动时不自动弹；`ScanDialog.show(activity)` 仍可用 |
| 宿主是 Splash、或不是本 App 的 Activity | 跳过，等下一个 Activity（进程内最多 3 次） |
| 宿主 onResume 后 1.2s 内被销毁 | 不 show、不写戳，让下一个 Activity 试 |
| 弹窗一次都没弹出来（3 次用完） | 一条兜底 Toast（`HZPT 扫描 · N 项未通过 ❌`），仍受 `scanPopupEnabled` 管 |

## 8. 真机截图位（待补）

装 `output\HZPT-RideCodeFix-1.5.0.apk` 后，按下面三种状态各截一张，放进 `docs\img\`，
再把文件名填进表格（**目前是空位，不要伪造截图**）。

| 状态 | 期望画面 | 截图文件名 | 状态 |
| --- | --- | --- | --- |
| 扫描中 | 蓝条 + `正在检查 3 / 7` + 当前项名字 + 进度条 | `docs\img\scan-scanning-20261207.png` | ⬜ 待补 |
| 全通过 | 绿条 + `✅ 全部方法扫描通过` + `6/6 项 · 用时 42ms` | `docs\img\scan-pass-20261207.png` | ⬜ 待补 |
| 有异常 | 橙条 + `N 项未通过` + 失败项（原因 + 建议）+ 可选折叠行 | `docs\img\scan-fail-20261207.png` | ⬜ 待补 |
| 夜间 | 深色卡片（同一状态即可，验证深浅色自适应） | `docs\img\scan-dark-20261207.png` | ⬜ 待补 |

## 9. 改这个界面时的注意事项

1. **不引用宿主任何资源 id**：没有 `R.layout` / `R.string` / `R.drawable`，也不引用
   `android.R.style.*`。文案是字面量，圆角/颜色/字号全是 dp/sp + `GradientDrawable`/自绘。
   宿主换主题、换资源名都不会让这里崩或变形。
2. **不要写非静态内部类**：build-tools 34 的 d8（R8 8.2.2-dev）解析「带 this$0、且外层本身是
   嵌套类」的类时会内部 NPE。最小复现 `A{B{非静态 C}}` → `A$B$C.class` 必崩。
   所有 listener 都是 `static final class Xxx implements View.OnClickListener`，持有 `Ui` 引用。
3. **不要在扫描线程碰 View**：`Ui` 实现 `ScanRunner.Listener`，四个回调都保证在主线程。
4. **任何异常都不许逃逸**：`show()` / 回调 / 渲染都包了 try/catch，失败只记日志 ——
   弹窗崩掉绝不能影响目标 App（铁律 1）。
5. **改文案要同步 `scripts\verify.py`**：§4 的字符串断言就在那里（`全部方法扫描通过`、
   `正在检查`、`项未通过`、`可选未命中`、`重新扫描` 等）。改完跑 `.\scripts\build.ps1 -Clean`。
