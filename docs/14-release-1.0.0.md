---
project: hzpt-ridecode
created: 2026-12-09
updated: 2026-12-09
status: active
summary: 对外正式版 1.0.0 的发版说明：编号为什么归零、面板精简与开关调整（核心能力不再可关）、重新扫描「回到面板」、产物与校验值、安装（必须先卸载旧模块）、已知边界、回退
env: Windows 11 / JDK 21 / LSPosed API 102 / 目标 App 3.5.14(111) / 模块 1.0.0 (code 1)
---

# 14 · 正式版 1.0.0

> 一句话：**功能一行没动，只把「界面上的重复」和「关掉就没了」这两件事修好，然后按正式版
> `1.0.0 (1)` 发出去。** 三层修复（T1-A / T1-B / T1-G）与观测层的代码原样保留。

## 1. 编号为什么归零

内部迭代从 `1.0.0` 一路走到 `1.8.1`（versionCode 1–12），每一步都是真机迭代的产物，
但**从没对外发布过**。操作方要求首发就是「正式版 1.0.0」，所以：

| 项 | 内部迭代（作废） | 正式版 |
| --- | --- | --- |
| versionName | 1.0.0 – 1.8.1 | **1.0.0** |
| versionCode | 1 – 12 | **1** |
| 产物 | `archive\builds-20261207\HZPT-RideCodeFix-*.apk` | `output\HZPT-RideCodeFix-1.0.0.apk` |

> ⚠ **代价必须知道**：Android 只认 versionCode 升级，`1 < 12`，所以手机上装过内部版的
> **必须先 `adb uninstall io.github.winmerdx.ridecode`** 再装正式版（否则 `INSTALL_FAILED_VERSION_DOWNGRADE`）。
> 卸载不影响目标 App 及其数据，三个开关（存在目标 App 的 prefs 里）也还在。
> 以后正式版每次发版，versionCode 都从 1 往上加，不再归零。

## 2. 这一版改了什么

### 2.1 「模块设置」面板：删重复、去括号（`docs/11`）

| 改动 | 之前 | 之后 |
| --- | --- | --- |
| 标题下的副标题 | `模块 1.8.1 · LSPosed API 102` | **删掉**（与下面三行逐字重复） |
| 「状态」分区标题 | 有 | **删掉**（五行自解释） |
| 「后端」行 | `modern` | **删掉**（对用户零信息量，诊断文本里仍有） |
| 「扫描详情」行 | `modern · API 102 · 目标 3.5.14(111)` | **删掉**（上面三行已说过） |
| 目标版本 | `com.dtdream.publictransit 3.5.14(111)` | `com.dtdream.publictransit 3.5.14` |
| 模块版本 | `模块 1.8.1 (12)` | `模块版本 1.0.0` |
| 行标题 | `框架` / `API` / `目标` / `模块` | `框架版本` / `API 版本` / `目标版本` / `模块版本` |
| 行顺序 | 后端·API·框架·目标·模块·最近扫描·扫描详情 | **框架版本·API 版本·目标版本·模块版本·最近扫描** |

`(versionCode)` 只在「复制诊断信息」的文本里保留 —— 那是给作者排查用的，用户不需要看。

### 2.2 开关只剩三个：「阻断后台超时重启」不再可关

操作方的意见：**「阻断超时重启这个选项不要，就默认开启的，这说模块的核心能力呀。」**

所以内部版那个开关（`blockBgRestartEnabled`）连同它的读取方法、prefs 键**整条删除**：
T1-G 装上就生效，没有任何入口能把它关掉 —— 用户不该有机会关掉核心能力、然后误以为模块坏了。

| 面板标题 | prefs 键 | 默认 | 关掉之后 |
| --- | --- | --- | --- |
| 启动时扫描弹窗 | `scanPopupEnabled` | 开 | 冷启动不自动弹（手动「重新扫描」照样能弹） |
| 注入提醒 Toast | `injectToastEnabled` | 开 | 不弹注入成功/失败那条（日志照打） |
| 阻断重启提示 Toast | `bgRestartToastEnabled` | 开 | **阻断照做**，只是不弹「已阻止后台超时重启」 |

> 注意第三行：能关的只有「说不说」，不是「做不做」。以前那条 Toast 是 T1-G 的固定附赠品，
> 想安静只能把整个阻断关掉 —— 现在两者彻底分开，且「做不做」不再由用户决定。

### 2.3 重新扫描：不再把面板关掉

| 之前（1.6.0–1.8.1） | 现在（1.0.0） |
| --- | --- |
| 点「重新扫描」→ **dismiss 面板** → 弹扫描窗 | 点「重新扫描」→ **面板保持打开**，扫描窗叠在上面 |
| 关掉扫描窗 → 掉回宿主设置页，想再看开关得重新点进来 | 关掉扫描窗 → **回到模块设置面板**，且「最近扫描」一行已刷新成本轮结论 |

实现：`ScanDialog.show(activity, onDismissed)` 多一个关闭回调；面板传
`SettingsPanel$RefreshRecent`，在 `onDialogDismissed()` 里跑一次。
若扫描窗已经开着（例如冷启动自动弹的那次还没关），面板不叠第二个，只提示
`扫描弹窗已经开着，关掉它就回到这里`。

### 2.4 顺带修掉的两处文档漂移

- `docs/03` §6.2 的冷启动骨架里还留着 `A.event.expiry.doublebus => 可选未命中` ——
  该项内部版 1.8.1 就删了，正式版同步删掉这一行，并把 `processed=7` 改成 `6`。
- `docs/03` §9 排错表的「TARGETS 项数不是 7」改成 6。

## 3. 交付校验（`.\scripts\build.ps1 -Clean` 全流程）

| 检查 | 结果 |
| --- | --- |
| `aapt2 dump badging` | `io.github.winmerdx.ridecode` versionCode **1** / versionName **1.0.0**，minSdk 23 / targetSdk 33 ✅ |
| dex | 75 个 ClassDef / 208 TypeId / 1,904 字符串；**无 `de/robv/*`、无 `io/github/libxposed/*`** ✅ |
| 模块类 | 45 个（含 `SettingsPanel$RefreshRecent`）全部在包内 ✅ |
| 扫描项 | `TARGETS` = **6 项**（A 主项 + 2 兄弟页 + B + G + PROBE）✅ |
| 已删层不留痕 | T2-C/T2-D/T2-F/T3-E（1.7.0）、T1-C/`SessionRefresh`（1.8.0）、双码页哨兵（1.8.1）在 dex 与源码里 **0 命中** ✅ |
| 核心能力不可关 | `blockBgRestartEnabled` / `blockBgRestart` / `KEY_BLOCK_BG_RESTART` 在 dex 与源码里 **0 命中**（反向断言）✅ |
| 新文案 / 新键 | `框架版本`/`API 版本`/`目标版本`/`模块版本`、`阻断重启提示 Toast`、`bgRestartToastEnabled`、`关掉弹窗就回到这里` 全部在包内 ✅ |
| 包内要素 | `classes.dex`、`assets/xposed_init`、`META-INF/xposed/{module.prop,java_init.list,scope.list}`、五个 mipmap ✅ |
| 自检总数 | `scripts\verify.py` **182/182 PASS** ✅ |
| 产物 / sha256 | `output\HZPT-RideCodeFix-1.0.0.apk`（99,465 B）· `86a1452ef563fa3bb17fb8f7defea62faa76a2b0f7b79ff98430c5206a789f0a` |

### 3.1 真机装包与注入核对（2026-12-10，Xiaomi 15 / `24129PN74C`）

| 检查 | 结果 |
| --- | --- |
| `adb install -r` | `Success`（同 versionCode 覆盖安装，不必先卸载） |
| 手机上 `base.apk` 的 sha256 | `86a1452e…9f0a`，**与构建产物逐字节一致**（`pm path` + `adb pull` + `Get-FileHash`）✅ |
| `dumpsys package io.github.winmerdx.ridecode` | `versionCode=1 versionName=1.0.0` ✅ |
| 冷启动注入 | `inject: Context 捕获路径就绪 3/3`；`bootstrap: backend=modern api=102 framework=LSPosed 2.2.1 main=true app=3.5.14/111` ✅ |
| 偏好行 | `prefs: scanPopupEnabled=… injectToastEnabled=… bgRestartToastEnabled=…` —— **只剩三个键**，旧的阻断开关不再被读写 ✅ |
| 观测层 / 入口 / 弹窗 | `TRACE: 观测点就绪`、`entry: 模块设置入口已就绪`、`dialog: 已挂钩 Activity.onResume` 全部就位 ✅ |
| 扫描结论 | `SCAN: —— 本轮共 6 项，通过 6，未通过 0，可选未命中 0，常量关闭 0，用时 366ms` ✅ |

### 3.2 真机界面验证（同一天，截图在 `logs\shot-*.png`）

| 检查 | 结果 |
| --- | --- |
| 面板五行、无副标题、无括号 | `logs\shot-05-panel-top.png`：`框架版本 LSPosed 2.2.1` / `API 版本 102` / `目标版本 com.dtdream.publictransit 3.5.14` / `模块版本 1.0.0` / `最近扫描 12-10 09:44 · 6/6 通过`，标题下**没有**副标题 ✅ |
| 开关只有三个 | 同一张图：启动时扫描弹窗 / 注入提醒 Toast / 阻断重启提示 Toast —— **没有**「阻断后台超时重启」✅ |
| 重新扫描**不关面板** | `logs\shot-08-after-rescan.png`：面板在后面（变暗但仍在），「方法扫描」叠在上面 `✅ 全部方法扫描通过 · 6/6 项 · 用时 366ms` ✅ |
| 关掉扫描窗**回到面板** | `logs\shot-09/10-*.png`：扫描窗消失，面板回到前台，`最近扫描` 变成 `12-10 10:02 · 6/6 通过` ✅ |
| 对应日志 | `panel: 用户点「重新扫描」→ 叠一层 ScanDialog（面板保持打开）` → `SCAN: —— 本轮共 6 项…` → `panel: 「最近扫描」已刷新 -> 12-10 10:02 · 6/6 通过` ✅ |

> 这一轮验证抓出一个**真 bug 并修掉了**：内部版的 `ScanHistory.record()` 只在 Bootstrap 启动那轮调用，
> 于是手动「重新扫描」后，面板上的**计数是新的、时间还是冷启动那一刻**（09:44 vs 10:02 自相矛盾）。
> 修法：`ScanDialog.Ui.onFinish` 里补一次 `ScanHistory.record(s)`（只主进程写，与 Bootstrap 同一纪律）。
> 复测日志见上表最后一行 —— 时间已跟着走。

## 4. 怎么装（三步）

```powershell
# 1) 卸载内部迭代版（versionCode 1–12 > 正式版的 1，不卸载装不上）
adb uninstall io.github.winmerdx.ridecode

# 2) 装正式版
adb install output\HZPT-RideCodeFix-1.0.0.apk

# 3) LSPosed 里打开开关 → 强停目标 App → 冷启
adb shell am force-stop com.dtdream.publictransit
adb logcat -s HZPT     # 看 SCAN:/T1-*/TRACE:
```

没有 adb 也能判断：注入成功会弹 `HZPT 模块已注入 · modern/api102 · 1.0.0`；
首个页面起来约 1.2s 后弹「方法扫描」（6 项全过就是 `✅ 全部方法扫描通过`）。
完整手册（npatch 侧、日志判读、排错表）见 **`docs/03-build-and-install.md`**。

> 版本号变了 → `lastShownStamp` 变 → **装完第一次冷启必弹一次扫描窗**（设计如此）。

## 5. 已知边界（与内部版一致，未因本版改变）

- **只对 3.5.14（versionCode 111）核对过**：类名/方法名全是这一版 smali 里核过的混淆名。
  App 一升级，弹窗会把 MISSING 逐条列出来，按 `docs/01` §3 的填表指南重核。
- **依赖「已登录」**：T1-A / T1-G 都要求 `LoginState` 判定已登录；未登录时回首页/回 Splash 是**正确**行为。
- **T1-G 依赖 `TopActivity` 能拿到栈顶**：拿不到时一律放行（不误拦）。
- **不改目标 App 的任何返回值语义**：只跳过 `void` 方法的执行（铁律：失败即放行）。
- **观测层与探针只读**：`Trace` 没有 `beforeSkip`，绝不改返回值、不拦 `finish()`。
- **无 launcher 图标 / 独立设置界面**：所有 UI 都在宿主进程里（刻意设计，见 `docs/01` §8）。
- **无 git**：回退靠 `archive\` 里的历史 APK + 本文与 `12`/`13` 的还原块。

## 6. 回退

```powershell
# 回内部迭代版（versionCode 更大，可直接覆盖安装）
adb install -r archive\builds-20261207\HZPT-RideCodeFix-1.8.1.apk

# 只想回退「重新扫描的关闭语义」：把 SettingsPanel.onRescan 里的 ScanDialog.show(a, …)
# 改回 ScanDialog.show(a)，并在它之前 dismiss()；其余改动互不影响
```

## 7. 前后对比（1.8.1 → 1.0.0，同一套工具链）

| 指标 | 1.8.1 | 1.0.0 | 变化 |
| --- | --- | --- | --- |
| 运行期开关 | 3 | **3** | 组成变了：删 `blockBgRestartEnabled`（核心能力常开）、加 `bgRestartToastEnabled` |
| 面板信息行 | 7 行 + 副标题 + 分区标题 | **5 行** | −3 行、−1 副标题、−1 分区标题 |
| 模块类（dex ClassDef） | 74 | **75** | +1（`SettingsPanel$RefreshRecent`） |
| dex 字符串池 | 1,900 | **1,904** | +4 |
| `classes.dex` | 139,880 B | **140,600 B** | +720 B |
| **APK** | 99,465 B | **99,465 B** | ±0（压缩后刚好抵消） |
| 自检项 | 171 | **182** | +11（新文案 / 新键 / 新类 / 3 条「核心能力不可关」反向断言） |
| versionCode | 12 | **1** | 归零（对外首发） |
