---
project: hzpt-ridecode
created: 2026-12-07
updated: 2026-12-10
status: active
summary: 正式版 1.0.0「模块设置」面板规格：五行信息（框架/API/目标/模块版本/最近扫描）、三个开关的语义与默认值（阻断后台超时重启不再可关）、重新扫描「面板不关」的关闭语义、复制诊断信息的内容清单、真机验证三步
env: Windows 11 / JDK 21 / LSPosed API 102 / 纯代码自绘（零宿主资源 id）/ 目标 App 3.5.14(111) / 模块 1.0.0 (1)
---

# 11 · 「模块设置」面板规格（正式版 1.0.0）

> **本版（1.0.0）改了什么**：删掉标题下的副标题、删掉「状态」分区标题与「后端」「扫描详情」
> 两行、行内不再带 `(versionCode)` 括号、「模块」改名「模块版本」、**删掉「阻断后台超时重启」
> 这个开关**（核心能力，装上就生效）、新增「阻断重启提示 Toast」、**重新扫描不再关面板**
> （关掉扫描弹窗回到面板并刷新「最近扫描」）。之前各版的形态见 `12-cleanup.md` / `13-drop-t1c.md`。

> 入口：宿主「设置」页（`SystemSettingActivity`）里新增的一行 **「模块设置」**
> （怎么插进去的见 `docs/10-settings-entry.md` §9）。
> 代码：`src\java\com\hzpt\ridecode\SettingsPanel.java`（面板）、`SettingsEntry.java`（入口行）、
> `ScanHistory.java`（最近扫描快照）、`ModulePrefs.java`（三个开关）。

## 0. 一句话

用户不用 adb、不用装别的 App，就能在宿主内部：**看一眼模块是否生效 → 重扫一遍 →
把诊断信息复制出来贴给作者 → 改三个开关**。

## 1. 面板结构（自上而下）

```
Dialog（window 背景透明，宽 = min(0.9 × 屏宽, 420dp)，高 = WRAP_CONTENT）
└─ LinearLayout(vertical, 圆角 16dp 卡片背景)
   └─ LinearLayout(vertical, padding 20/16/20/16)   ← v1.7.1 起顶部没有 View 色条
      ├─ TextView          18sp   模块设置                      ← 标题（1.0.0 起**没有**副标题）
      ├─ MaxScroll(≤62% 屏高)       ← 以下三节可滚动
      │   ├─ 5 行 kv（框架版本 / API 版本 / 目标版本 / 模块版本 / 最近扫描，见 §2）
      │   ├─ 「操作」 13sp 灰
      │   ├─ [重新扫描] [复制诊断信息]  ← 两个 pill 按钮
      │   ├─ 12sp 灰：'「重新扫描」会打开扫描弹窗重跑一遍全部检查项，关掉弹窗就回到这里'
      │   ├─ 「开关」 13sp 灰
      │   └─ 3 × 开关块（标题 15sp + Switch / 说明 13sp 灰）
      ├─ TextView          13sp   日志：adb logcat -s HZPT       ← 固定指引，不滚动
      └─ LinearLayout(gravity=END, paddingTop 14)
         └─ [关闭]  次按钮 pill
```

样式与 `ScanDialog` 同构：**直接复用** `ScanDialog.Palette` / `ScanDialog.rounded` /
`ScanDialog.dp` / `ScanDialog.MaxScroll`（不复制第二份配色表）。
v1.7.1 起与扫描弹窗一起**去掉了顶部 4dp 色条**（用户要求），卡片顶部直接是标题；
面板本来也没有「扫描中 / 通过 / 异常」三态，去掉后两处视觉完全一致。

## 2. 字段表（1.0.0 精简后只剩五行）

顺序就是排障顺序：**框架通没通 → API 对不对 → 目标对不对 → 模块是哪个版本 → 上一轮结论**。

| # | 行标题 | 值来源 | 例 | 空/异常时 |
| --- | --- | --- | --- | --- |
| 1 | 框架版本 | `HookApi.frameworkName() + " " + frameworkVersion()` | `LSPosed 2.2.1` | `未连接` |
| 2 | API 版本 | `HookApi.apiVersion()` | `102` | `0` |
| 3 | 目标版本 | `Targets.TARGET_PACKAGE + " " + 版本名` | `com.dtdream.publictransit 3.5.14` | 报告没有就问 `PackageManager`；再失败 `?` |
| 4 | 模块版本 | `BuildInfo.VERSION_NAME` | `1.0.0` | — |
| 5 | 最近扫描 | `ScanHistory.timeText() + " · " + statusText()` | `12-10 09:45 · 6/6 通过` | `— · 未扫描` |

**删掉的四样东西**（用户原话：「很多信息是重复的」「不明所以的括号」）：

| 删掉的 | 为什么 |
| --- | --- |
| 副标题 `模块 1.0.0 · LSPosed API 102` | 与第 1、2、4 行逐字重复 |
| 「状态」分区标题 | 下面五行自解释，标题只占地方 |
| 「后端」行（`modern` / `legacy`） | 对用户零信息量；排查看日志或「复制诊断信息」 |
| 「扫描详情」行（`modern · API 102 · 目标 3.5.14(111)`） | 第 1/2/3 行已经把这三样都说过了 |
| `(versionCode)` 括号（`3.5.14(111)` / `1.0.0 (1)`） | 构建号对用户没有意义；作者要的话在诊断文本里 |

`statusText()` 的三态（入口行右侧与面板「最近扫描」共用同一份逻辑）：

| 条件 | 文案 |
| --- | --- |
| 进程内 `ScanReport` 有项，失败 0 | `6/6 通过` |
| 进程内 `ScanReport` 有项，失败 N>0 | `N 项异常` |
| 进程内没有，但 prefs 有快照 | 同上两条（用快照里的计数） |
| 都没有 | `未扫描` |

> 读取顺序是**先活报告、后落盘快照**：用户刚在面板里点过「重新扫描」，行上必须是新结果，
> 不能是启动时那份旧快照。1.0.0 起这一点是**实时**的 —— 扫描弹窗一关，`RefreshRecent`
> 回调就把这一行重画一遍（`panel: 「最近扫描」已刷新 -> …`）。

## 3. 三个开关：语义、默认值、写在哪

| 面板标题 | prefs 键 | 默认 | 关掉之后的行为 | 谁在读它 |
| --- | --- | --- | --- | --- |
| 启动时扫描弹窗 | `scanPopupEnabled` | `true` | 冷启动**不再自动弹**扫描弹窗；用户手动点「重新扫描」照样能弹 | `ScanDialog.due()` / `ShowTask` 兜底 Toast |
| 注入提醒 Toast | `injectToastEnabled` | `true` | 不再弹「HZPT 模块已注入 / 注入失败」那条 Toast（结论仍在日志与弹窗里） | `Notifier` |
| 阻断重启提示 Toast | `bgRestartToastEnabled` | `true` | 阻断照做、**只是不弹**「已阻止后台超时重启（停留乘车码）」 | `Notifier.bgRestartSuppressed` |

> **「阻断后台超时重启」不在这个表里**（1.0.0 定稿）：它是模块的核心能力，装上就生效。
> 内部版给过它一个开关（键 `blockBgRestartEnabled`），操作方的意见是「这说模块的核心能力呀」，
> 于是键、读取方法、面板行**整条删除**；`verify.py` 里有 3 条反向断言盯着它不许复活。
> 留在面板上的三个开关都只影响「弹不弹 / 说不说」，没有一个能让模块失去修复能力。

每个开关下面那行 13sp 灰字是**用户视角的后果**，不是技术解释：

| 开关 | 说明文案 |
| --- | --- |
| 启动时扫描弹窗 | 冷启动后自动弹出「方法扫描」，列出本轮没挂上的钩子与可能原因 |
| 注入提醒 Toast | 注入成功/失败时弹一条 Toast，不看日志也知道模块是否生效 |
| 阻断重启提示 Toast | 阻断后台超时重启时弹一条提示；关掉只是不弹，阻断照做 |

存储位置：**目标 App 自己的** `SharedPreferences`（文件名 `hzpt_ridecode`，与 `State` 同一个文件）。
理由见 `State.java` 头注释：注入进程的 uid 就是目标 App 的 uid，读写零延迟，不存在跨 uid 同步问题。

## 4. 两个操作

### 4.1 重新扫描（1.0.0 起：面板不关）

```
点按钮 → ScanDialog.show(activity, onDismissed)  ← 面板保持打开，扫描窗叠在上面
        → 内部 ScanRunner.start(...) + 状态机
        → 关掉扫描窗（关闭按钮 / 返回 / 点外部）→ 回到面板 + onDismissed 刷新「最近扫描」
```

**为什么不自己调 `ScanRunner.start`**：`ScanDialog.show` 内部就是 `ScanRunner.start(...)`。
若抢在它前面 start，`ScanRunner.sRunning` 已被占，弹窗会一路重试 6 次后落到
「扫描未启动 · 上一轮扫描还没结束」这个**诚实但误导**的终态 —— 用户看到的就是假故障。
所以扫描逻辑一行没重写，全部复用 v1.5.0 的 `ScanRunner` + `ScanDialog`。

**为什么不再先 dismiss 面板**：内部版 1.6.0–1.8.1 是「关面板 → 弹扫描窗」，用户关掉扫描窗
直接掉回宿主设置页，想再看一眼开关就得重新点进来（用户反馈原话：「不应该直接关闭，
要回到模块设置的窗口」）。现在两个 Dialog 叠着，关掉上面那层就露出面板。

若扫描弹窗已经开着（比如启动时自动弹的那次还在），面板不会叠第二个，而是提示
`扫描弹窗已经开着，关掉它就回到这里`。

### 4.2 复制诊断信息

写进剪贴板（`ClipData.newPlainText("HZPT 诊断", …)`）并 Toast **「已复制」**。内容顺序
（**面板上删掉的东西这里全都保留** —— 这是给作者看的）：

```
HZPT 模块诊断
模块：1.0.0 (1)
后端：modern
API：102
框架：LSPosed 2.2.1
目标：com.dtdream.publictransit 3.5.14(111)
最近扫描：2026-12-10 09:45:12 · 6/6 通过
扫描详情：modern · API 102 · 目标 3.5.14(111)
开关：scanPopupEnabled=true injectToastEnabled=true bgRestartToastEnabled=true

—— 本轮扫描明细 ——
（ScanReport.toText()：框架/目标/进程/模块/扫描总账/环境探针/登录态/每项一行/追踪点）

日志：adb logcat -s HZPT
```

进程内没有报告时，明细那一段换成「本进程内没有扫描报告，以上是上次落盘的摘要」；
从没扫描过则是「还没有扫描过」。**不含 token、手机号、用户标识**，只有版本号与检查项。

## 5. 生效时机

| 改动 | 什么时候生效 | 机制 |
| --- | --- | --- |
| 三个开关 | **立刻**（同进程内下一次判定） | `ModulePrefs.set()` 落盘后**马上刷新**进程内缓存；热路径读的是 ≤500ms 缓存，不会每次读盘 |
| 下拉/重进设置页 | 入口行右侧状态刷新 | 行文本在注入时取一次（`ScanHistory.statusText()`） |
| 「重新扫描」 | 立刻（叠在上面的弹窗里原地跑） | `ScanRunner` 代数作废旧回调，`onFinish` 恰好一次；关掉弹窗时刷新面板「最近扫描」 |
| 重启 App | 开关值仍是上次的值 | 落在目标 App 的 prefs 里，卸载 App 才会丢 |

## 6. 失败时的表现（零崩溃契约）

| 分支 | 表现 | 日志 |
| --- | --- | --- |
| 宿主已在 `finishing/destroyed` | 不弹面板 | `panel: 宿主已在 finishing/destroyed，不弹面板` |
| 已经有一个面板开着 | 忽略，不叠第二个 | `panel: 面板已经开着，忽略重复调用` |
| 构建视图抛异常 | 什么都不弹，设置页照常 | `panel: 构建面板界面失败（已忽略，不影响 App）` |
| 扫描弹窗已开着时点「重新扫描」 | 只 Toast 提示，不叠第二个 | `panel: 用户点「重新扫描」→ 叠一层 ScanDialog（面板保持打开）` |
| 关闭回调里刷新失败 | 面板照常显示旧值，不影响关闭 | `panel: 刷新「最近扫描」失败（已忽略）` |
| 剪贴板不可用 | Toast「剪贴板不可用，已把诊断信息写进日志」+ 全文进日志 | `panel: 诊断信息（剪贴板不可用）…` |
| 写开关失败 | 只记日志，UI 上开关仍会拨动（本次不生效） | `panel: 写开关 xxx 失败（已忽略）` |

## 7. 真机验证三步

前置：`adb uninstall io.github.winmerdx.ridecode` → 装 `output\HZPT-RideCodeFix-1.0.0.apk`
（正式版 versionCode=1，覆盖安装会被拒），确认模块已启用 + 作用域含本 App，**强停一次再冷启**。

**第 1 步 · 入口在不在**

1. 底部「我的」→ **左上角齿轮**（不是右上角，右上是消息中心）→ 标题「设置」。
2. 滚到最底：`应用外悬浮窗显示` 下面、「退出登录」上面应有 **「模块设置」**，
   右侧灰字为 `N/N 通过` / `N 项异常` / `未扫描`。
3. 日志：`adb logcat -s HZPT | findstr "entry:"` 期望
   `entry: 方案 A 注入成功 · 行=host:PersonalEntryView · 位置=第 23 位（tv_logout 之前）…`

**第 2 步 · 面板对不对**

1. 点「模块设置」→ 圆角卡片，第一行就是标题「模块设置」，**下面没有**「模块 1.0.0 · LSPosed API 102」
   那一行副标题。
2. 五行信息，**没有**「状态」「后端」「扫描详情」，值里**没有**括号：
   `框架版本 LSPosed …` / `API 版本 102` / `目标版本 com.dtdream.publictransit 3.5.14` /
   `模块版本 1.0.0` / `最近扫描 12-10 09:45 · 6/6 通过`。
3. 开关区应有**三个**：启动时扫描弹窗 / 注入提醒 Toast / 阻断重启提示 Toast ——
   **没有**「阻断后台超时重启」（核心能力，不提供关闭）。
4. 点「重新扫描」→ **面板不消失**，扫描弹窗叠在上面，`正在检查 i / N` 逐项推进；
   关掉扫描弹窗 → **回到模块设置面板**，且「最近扫描」已变成这一轮的结论。
5. 点「复制诊断信息」→ Toast「已复制」→ 粘贴到记事本，内容应与 §4.2 的顺序一致
   （含后端/扫描详情/versionCode —— 这些只在文本里）。

**第 3 步 · 开关真的生效**

1. 把「启动时扫描弹窗」关掉 → `adb shell am force-stop com.dtdream.publictransit` → 重新打开 App：
   **不再自动弹**扫描弹窗；再进设置页，开关仍是关的（说明落盘成功）。
2. 复现 `docs/07-root-cause-background-restart.md` §12 的三步（进乘车码 → 后台等过阈值 →
   点快捷方式）→ 应**停在乘车码页**。**没有任何开关能让它失败** —— 这正是 1.0.0 的取舍：
   核心能力不提供关闭入口。
3. 把「阻断重启提示 Toast」关掉 → 再走一遍第 2 条 → 仍**停在乘车码页**，但**不再弹** Toast；
   日志里应看到 `toast: bgRestartToastEnabled=false，跳过「已阻止后台超时重启」提示`。
4. 日志：`adb logcat -s HZPT | findstr "panel:"` 应看到
   `panel: 开关 bgRestartToastEnabled = false（已落盘，进程内立刻生效）`。

## 8. 改这个面板时的注意事项

1. **不引用宿主任何资源 id**：文案是字面量，颜色/圆角/字号是 dp/sp + `GradientDrawable`。
2. **不写非静态内部类、不写匿名类、不写 lambda**：build-tools 34 的 d8（R8 8.2.2-dev）
   解析「带 this$0 且外层本身是嵌套类」的类时会内部 NPE
   （最小复现 `A{B{非静态 C}}` → `A$B$C.class` 必崩）。所有 listener 都是 `static final class`。
3. **任何异常都不许逃逸**：`show()` / 四个动作 / 视图构建全部包 try/catch。
4. **改文案要同步 `scripts\verify.py`**：`模块设置` / `复制诊断信息` / 三个开关标题 /
   五行信息标题 / `日志：adb logcat -s HZPT` / `已复制` / `未扫描` / `项异常` 都在断言里。
5. **加/删开关**要同步三处：`ModulePrefs.KEYS/DEFAULTS`、本文件 §3、`verify.py` 的键名断言。
6. **别给核心能力加开关**：T1-A / T1-B / T1-G 三层是模块存在的理由，只由构建期常量
   `Targets.ENABLE_*` 控制（改它要重新构建，见 `docs/01` §3）。
