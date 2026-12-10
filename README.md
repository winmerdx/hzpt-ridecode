---
project: hzpt-ridecode
created: 2026-12-07
updated: 2026-12-09
status: active
summary: 对外正式版（1.0.0）—— 杭州公共交通（com.dtdream.publictransit 3.5.14）LSPosed 模块：让桌面「乘车码」快捷入口不再被踹回首页。三个真机验证有效的层次：T1-A 出口拦截 + T1-B 生产点拦截（1006）+ T1-G 阻断后台超时重启（真凶修复）；外加 TRACE 只读观测层与 PROBE 链路探针。内部迭代 1.0.0–1.8.1 已作废并归档；正式版编号归零为 1.0.0 / versionCode 1：面板精简（删副标题/状态/后端/扫描详情/括号）、删掉「阻断后台超时重启」开关（核心能力常开）、新增「阻断重启提示 Toast」、重新扫描不再关面板；自检 182 项全 PASS
env: Windows 11 / JDK 21 / LSPosed API 102 (libxposed) + legacy de.robv 双入口 / 兼容 npatch / 无 Gradle 构建 / 无 git / 测试机 Xiaomi 15（3.5.14/111）
---

# 项目：杭州公共交通 · 乘车码快捷入口修复（LSPosed 模块，正式版 1.0.0）

## 目标

1. **主功能**：App 内「快捷入口/桌面快捷方式」直接进乘车码时，原本会**进入失败并跳回首页**。
   用 LSPosed 模块在目标进程内挂钩把它修好 —— **停在乘车码页并能出码**。
2. **可观测性**：新装 / 更新 / 模块更新后首次启动弹一次「方法扫描」，列出框架是否连上、
   每项钩子是否命中（**6 项**），让用户一眼判断模块是否有效 —— 不靠"感觉生效了"。
3. **模块自身仍是「无界面 APK」**（无 launcher Activity、无独立 Activity）：界面全部做在宿主进程里
   —— 扫描弹窗（`ScanDialog`）与宿主设置页里的「模块设置」面板（`SettingsEntry` + `SettingsPanel`）；
   状态写在目标 App 自己的 `SharedPreferences`。

## 正式版形态（1.0.0）

### 功能清单

| # | 能力 | 实现 | 状态 |
| --- | --- | --- | --- |
| 1 | **修主故障**：停车码页不再被踹回首页 | T1-A / T1-B / T1-G（见下表） | ✅ 真机验证 |
| 2 | **只读取证**：谁进了码页 / 谁调了 `C0()` / 谁 `finish()` | `Trace`（19 个追踪点，`TRACE:` 前缀） | ✅ 真机在用 |
| 3 | **链路探针**：证明「类解析→挂钩→弹窗」通 | `PROBE`（`SplashActivity#onCreate`） | ✅ |
| 4 | **扫描弹窗**：逐项过、只列失败项与原因 | `ScanRunner` + `ScanDialog` | ✅ |
| 5 | **设置页入口**：宿主「设置」里插一行「模块设置」 | `SettingsEntry`（id 锚点 + 三道判定 + 方案 C 兜底） | ✅ |
| 6 | **模块设置面板**：五行信息 / 重扫 / 复制诊断 / 三个开关 | `SettingsPanel` + `ModulePrefs` | ✅ |
| 7 | **即时反馈**：注入成功/失败 Toast、阻断后台重启 Toast（可单独关） | `Notifier` | ✅ |
| 8 | 双入口（modern libxposed API 102 + legacy de.robv） | `ModernEntry` / `LegacyEntry` → `HookApi` 门面 | ✅ |

### 三个有效层次（真机日志逐条验证过）

| 层 | 挂钩点（真实签名） | 条件 | 作用 | 日志判据 |
| --- | --- | --- | --- | --- |
| **T1-A** 出口拦截 | `CarYardsActivity#onEventMainThread(ib.z)` + 兄弟页 `PayBusCodeActivity` / `BusCodeFragment` | `ib.z.a == true`（过期信号）**且**已登录 | 跳过 `toast + finish()`，不再退回首页 | `T1-A: … -> skip finish()` |
| **T1-B** 生产点拦截 | `AYardPassFragment$d#onError(cn.yimatong.bean.Req)` | 错误码命中 `1006` | 不再投递 `ib.z(true)`（从源头断掉过期事件） | `T1-B: … code="SDKErr1006" -> skip post ib.z(true)` |
| **T1-G** 阻断后台超时重启（**真凶修复**） | `mb.j#c()V`（零参 void） | 栈顶是码页（`TopActivity`）**且**已登录 | 跳过整个 `c()`，即「这次不重启」→ 不再 `D1(true)→Splash→首页` | `T1-G: 阻断后台超时重启 (top=CarYardsActivity…)` + `T.bg.restart suppressed` |

> **已删除的五条层**：`T2-C` token 校验旁路 / `T2-D` 强制 H5 / `T2-F` 强制已登录 /
> `T3-E` 置空回首页（内部版 v1.7.0，**`docs/12-cleanup.md`**），以及 `T1-C` 会话自愈
> （内部版 v1.8.0，**`docs/13-drop-t1c.md`**）。删它们的理由是同一条：真机日志证明一次都没命中过。
> `T1-C` 还多一层原因 —— 它的成因假设（「杀进程重开就好」）本身就是误读。

### 真机验证结论（`logs\lsposed-20261207-1206\…`）

- `A.event.expiry`（+2 个兄弟页）、`B.sdk.1006`、`T1-G` **真实命中**；`T1-G` 那条
  「闲置超时后点快捷方式 → 闪一下回首页」被逐次阻断，是这次修复的关键。
- `T1-C`（会话自愈）从未被触发：1006 判定点 `c.a#a(token)` 返回 **true**（token 一致），
  说明当时的成因假设是错的 —— **v1.8.0 已整层删除**（`docs/13-drop-t1c.md`）。
- A/B 在 1.1.x~1.2.0 期间**一次都没命中**过，正是 1.3.0 观测层（`TRACE`）把真凶找出来的原因
  （见 `docs/06`、`docs/07`）。

### 构建与安装（三步）

```powershell
# 1) 构建 + 自检（必须看到 PASS：182/182 项全部通过）
cd C:\Users\winmer\Documents\ds4pj\hzpt-ridecode
.\scripts\build.ps1 -Clean

# 2) 装（正式版 versionCode=1，装过内部迭代版(1–12)的必须先卸载；模块没有桌面图标）
adb uninstall io.github.winmerdx.ridecode
adb install output\HZPT-RideCodeFix-1.0.0.apk

# 3) 在 LSPosed 里打开本模块开关 → 强停目标 App → 点桌面「乘车码」确认停在码页
adb shell am force-stop com.dtdream.publictransit
adb logcat -s HZPT      # 看 SCAN:/T1-*/TRACE: 三类行
```

没 adb 也能判断：注入成功会弹一条 `HZPT 模块已注入 · modern/api102 · 1.0.0`。
完整手册（含 npatch 侧、日志判读、排错表）见 **`docs/03-build-and-install.md`**。

## 文件地图

| 路径 | 内容 |
| --- | --- |
| `src/AndroidManifest.xml` | 模块 manifest（`xposedmodule` 等四项 meta-data） |
| `src/java/com/hzpt/ridecode/` | 全部源码（21 个文件 / 74 个 dex 类） |
| `src/assets/xposed_init` | legacy 入口 → `LegacyEntry` |
| `src/META-INF/xposed/` | modern 三件套：`module.prop` / `java_init.list` / `scope.list` |
| `src/res/` | 只有图标（五个密度 mipmap）与两个空壳 values |
| `scripts/build.ps1` | 构建入口（导出工具变量 → build.py → verify.py） |
| `scripts/build.py` | 无 Gradle 流水线：aapt2 → javac → d8 → zip → zipalign → 签名；**版本号唯一来源**（现在是 `1.0.0` / code `1`） |
| `scripts/verify.py` | 构建后自检 180 项（含「已删层不许复活」反向断言） |
| `output/` | **只放正式版**：`HZPT-RideCodeFix-1.0.0.apk` + `.sha256` |
| `archive/builds-20261207/` | 内部迭代 1.0.0–1.8.1 的 apk 与 `.sha256`（证据，不删；注意里面那个 1.0.0 是**内部首发**，不是对外正式版） |
| `archive/dropped-t1c-20261207/` | 被删掉的 `SessionRefresh.java` 原文（T1-C 整层，见 `docs/13`） |
| `cache/apktool-full/` | 目标 App 3.5.14 的全量 smali（复核 `Targets` 用的只读快照） |
| `cache/` | 构建中间产物（可清） |
| `logs/` | 真机 LSPosed 日志、构建日志、自检报告 |
| `docs/` | 见下面的索引 |
| `tools/` | 公共工具库索引（已安装到 `C:\Tools\Lsposed`） |
| `C:\Tools\README.md` | **工具库 agent 手册**（工作区外、工具根目录）：任务→工具导航、R1–R10 硬规则、构建/反编译/adb 配方、排障表、环境自检 |

### 源码类一览（终版）

| 文件 | 职责 |
| --- | --- |
| `Targets.java` | **目标表**（6 项）+ 构建期开关 + 追踪点表 |
| `Hooker.java` / `HookImpl.java` | 反射查找挂钩 / 业务钩子体（T1-A、T1-B、T1-G） |
| `HookApi.java` | 唯一门面（legacy + modern 两个后端实现） |
| `Injector.java` / `LegacyEntry.java` / `ModernEntry.java` | 注入与双入口 |
| `Bootstrap.java` | Application 起来后的主流程 |
| `LoginState.java` / `TopActivity.java` | 登录态三级降级 / 栈顶 Activity 追踪（T1-G 的唯一输入） |
| `Trace.java` | 观测层（19 点，只读） |
| `ScanReport.java` / `ScanRunner.java` / `ScanDialog.java` / `ScanHistory.java` | 扫描结果模型 / 可观察扫描流 / 扫描弹窗 / 跨进程快照 |
| `ModulePrefs.java` / `State.java` | 偏好层（**三个开关**）/ 弹窗时间戳与健康度 |
| `SettingsEntry.java` / `SettingsPanel.java` | 设置页入口行 / 「模块设置」面板（五行信息 + 三个开关 + 重新扫描「面板不关」） |
| `Notifier.java` / `Log.java` | Toast 反馈 / 统一日志出口（`TAG=HZPT`） |

## 已知边界

- **只对 3.5.14（versionCode 111）核对过**：类名/方法名全是这一版 smali 里核过的混淆名
  （`c.a`、`mb.k`、`mb.j`、`ib.z`…）。App 一升级，弹窗会把 MISSING 逐条列出来，按
  `docs/01` §3 的填表指南重核即可。
- **依赖「已登录」**：T1-A / T1-G 都要求 `LoginState` 判定已登录；未登录时回首页/回 Splash 是**正确**行为。
- **T1-G 依赖 `TopActivity` 能拿到栈顶**：拿不到时一律放行（不误拦），真机上是能拿到的。
- **不改目标 App 的任何返回值语义**：只跳过 `void` 方法的执行（铁律：失败即放行、绝不伪造对象）。
- **观测层与探针只读**：`Trace` 没有 `beforeSkip`，绝不改返回值、不拦 `finish()`。
- **versionCode 归零**：正式版是 `1.0.0 (1)`，比内部迭代版（最高 `1.8.1 (12)`）小 ——
  **手机上装过内部版的必须先 `adb uninstall io.github.winmerdx.ridecode`**，之后正式版之间才能覆盖升级。
- **无 git**：本工程未初始化版本控制，回退靠 `docs/12-cleanup.md` / `docs/13-drop-t1c.md` 的还原块
  + `archive/` 里的历史 APK 与被删源码。
- **不提供 launcher 图标 / 独立设置界面**：所有 UI 都在宿主进程里（这是刻意的设计，见 `docs/01` §8）。

## 文档索引（`docs/01`–`14`）

| 文档 | 内容 | 面向 |
| --- | --- | --- |
| `01-architecture.md` | 架构、注入时序、双入口、目标表填法与铁律、避坑清单 | 改代码前必读 |
| `02-analysis.md` | 逆向分析：故障链路、A~F 六处候选点、实现对照（§7） | 想搞清「为什么挂这里」 |
| `03-build-and-install.md` | **正式版**构建 / 安装 / 日志判读 / 三步验证 / 排错表 | 只想跑起来 |
| `04-tool-library.md` | 公共工具库（`C:\Tools\Lsposed`）索引与约定 | 换机器/换工具链 |
| `05-session-refresh.md` | SDKErr1006 的静态成因分析（**§3 起的 T1-C 施工图已废弃**） | 排查取码失败 |
| `06-trace-build.md` | 观测层设计：19 个追踪点清单 + `TRACE:` 判读手册 | 想再取一次证 |
| `07-root-cause-background-restart.md` | **根因定论**：后台超时重启时序 + T1-G 修复与回退 | 判断「为什么又闪回首页」 |
| `08-icon.md` | 图标生成（Pillow → 五密度 mipmap） | 换图标 |
| `09-scan-ui.md` | 扫描弹窗规格：状态机 / 文案 / **关闭语义（§2.1）** / 颜色尺寸（6 项） | 改弹窗 |
| `10-settings-entry.md` | 宿主设置页结构分析 + 入口注入施工图（§9 = 实现对照） | 改设置入口 |
| `11-module-settings.md` | 「模块设置」面板规格（五行信息 / 三个开关 / 关闭语义 / 生效时机） | 改面板 |
| `12-cleanup.md` | **内部版 1.7.0 收尾清理**：删了什么、为什么、怎么回退 | 想知道「1.6.0 → 1.7.0 动了什么」 |
| `13-drop-t1c.md` | **内部版 1.8.0 删 T1-C**：为什么它是猜想、成因结论更正、怎么回退 | 想知道「为什么没有会话自愈了」 |
| **`14-release-1.0.0.md`** | **正式版发版说明**：编号为什么归零、这一版改了什么、校验值、安装、回退、前后对比 | 发版 / 交接 |

## 交付校验（1.0.0，`.\scripts\build.ps1 -Clean` 全流程）

| 检查 | 结果 |
| --- | --- |
| `aapt2 dump badging` | `io.github.winmerdx.ridecode` versionCode **1** / versionName **1.0.0**，minSdk 23 / targetSdk 33 ✅ |
| dex | 75 个 ClassDef / 208 TypeId / 1,909 字符串；**无 `de/robv/*`、无 `io/github/libxposed/*`** ✅ |
| 扫描项 | `TARGETS` = **6 项**（A 主项 + 2 兄弟页 + B + G + PROBE）✅ |
| 已删层不留痕 | `T2-C/T2-D/T2-F/T3-E` 与其常量（内部版 1.7.0）、`T1-C`/`SessionRefresh`（内部版 1.8.0）、双码页哨兵（内部版 1.8.1）在 dex 与源码里**全部 0 命中** ✅ |
| 旧弹窗 | `ScanPopup*` 的 ClassDef = 0、TypeId = 0 ✅ |
| 包内要素 | `classes.dex`、`assets/xposed_init`、`META-INF/xposed/{module.prop,java_init.list,scope.list}`、五个 mipmap ✅ |
| 文案 / prefs key | 面板五行标题 + 三个开关标题与键（`scanPopupEnabled` / `injectToastEnabled` / `bgRestartToastEnabled`）在包内 ✅ |
| 核心能力不可关 | `blockBgRestartEnabled` / `blockBgRestart` / `KEY_BLOCK_BG_RESTART` 在 dex 与源码里 **0 命中**（T1-G 没有运行时开关）✅ |
| 自检总数 | `scripts\verify.py` **182/182 PASS** ✅ |
| 产物 / sha256 | `output\HZPT-RideCodeFix-1.0.0.apk`（99,465 B）· `86a1452ef563fa3bb17fb8f7defea62faa76a2b0f7b79ff98430c5206a789f0a` |

### 收尾清理的效果（1.6.0 → 1.7.0，同一套工具链）

| 指标 | 1.6.0 | 1.7.0 | 变化 |
| --- | --- | --- | --- |
| 扫描项 | 11 | **7** | −4（删掉四条实验层） |
| 源码非空行 | 8,635 | 8,499 | −136 |
| dex 字符串池 | 2,176 | 2,123 | −53 |
| `classes.dex` | 160,088 B | 156,164 B | −3,924 B |
| **APK** | 111,753 B | **107,657 B** | **−4,096 B（−3.7%）** |
| 自检项 | 154 | 170 | +16（反向断言 + 项数 + 无悬空引用 + mipmap） |

### 删 T1-C 的效果（1.7.1 → 1.8.0，同一套工具链）

| 指标 | 1.7.1 | 1.8.0 | 变化 |
| --- | --- | --- | --- |
| 运行期开关 | 4 | **3** | −1（`autoRecoverEnabled` 随层删除） |
| 模块类（dex ClassDef） | 80 | **74** | −6（`SessionRefresh` 及其 2 个内部类 + 匿名类） |
| dex 字符串池 | 2,118 | **1,900** | −218 |
| `classes.dex` | 155,616 B | **139,880 B** | −15,736 B |
| **APK** | 107,657 B | **99,465 B** | **−8,192 B（−7.6%）** |
| 自检项 | 170 | **171** | +1（删 8 项正向断言，加 13 项反向断言 + 14 个源码标识符） |
| 扫描项 | 7 | **6** | −1（双码页哨兵项，见 `13` §7） |

### 正式版的效果（1.8.1 → 1.0.0，同一套工具链）

| 指标 | 1.8.1 | 1.0.0 | 变化 |
| --- | --- | --- | --- |
| 运行期开关 | 3 | **3** | 组成变了：删「阻断」开关（核心能力常开）、加「阻断重启提示」开关 |
| 面板信息行 | 7 行 + 副标题 + 分区标题 | **5 行** | −3 行、−1 副标题、−1 分区标题 |
| 模块类（dex ClassDef） | 74 | **75** | +1（`SettingsPanel$RefreshRecent`） |
| dex 字符串池 | 1,900 | **1,904** | +4 |
| `classes.dex` | 139,880 B | **140,600 B** | +720 B |
| **APK** | 99,465 B | **99,465 B** | ±0（压缩后刚好抵消） |
| 自检项 | 171 | **182** | +11（新文案 / 新键 / 新类 / 3 条反向断言） |
| versionCode | 12 | **1** | 归零（对外首发，见 `14` §1） |

## 版本历史

> **内部迭代（1.0.0–1.8.1，versionCode 1–12）全部作废并归档在 `archive\builds-20261207\`；
> 对外正式版从 1.0.0 / versionCode 1 重新起算。** 下表两个 1.0.0 不是同一个包：
> 「内部 1.0.0」是 2026-12-07 的流水线打通版（33,525 B），正式版是 2026-12-09 的发版（99,465 B）。

| 版本 | 一句话 | 文档 |
| --- | --- | --- |
| 内部 1.0.0 | 工程与构建流水线打通 | `01`、`03` |
| 1.1.0 | 目标表 + 分层钩子落地（真机**完全没生效**：`Application#attachBaseContext` 必抛） | `01` §4.1 |
| 1.1.1 | 三路隔离的 Context 捕获 + 作用域静态声明 + 注入 Toast | `01` §4 |
| 1.2.0 | ~~T1-C 会话自愈 + 5 项自检~~（**1.8.0 已删除**） | `05`、`13` |
| 1.3.0 | 观测版（TRACE 19 点）：证明 A/B 从未被走到 | `06` |
| 1.4.0 | 真凶定论 + T1-G（阻断后台超时重启） | `07` |
| 1.5.0 | 界面/偏好层重构（`ModulePrefs` / `ScanRunner` / `ScanDialog`，删旧 `ScanPopup`） | `09`、`11` |
| 1.6.0 | 设置页入口 + 「模块设置」面板 + 跨进程快照 | `10` §9、`11` |
| 1.7.0 | **收尾清理**：删 T2-C/T2-D/T2-F/T3-E 与全部死代码，项数 11→7 | `12` |
| 1.7.1 | **去色条**：扫描弹窗与设置面板顶部的 4dp 色条移除，纯视觉改动、行为零改动；versionCode 10 | `09` §4、`11` §1 |
| 1.8.0 | **删 T1-C**：会话自愈整层移除（真机从未触发 + 成因假设是错的）；开关 4→3、模块类 80→74、APK −8 KB | `13` |
| 1.8.1 | **删双码页哨兵**：`DoubleBusCodeActivity` 那项 3.5.14 根本没有 `onEventMainThread`，删后扫描项 7→6 | `13` §7 |
| **正式 1.0.0** | **对外首发**：面板精简（删副标题/状态/后端/扫描详情/括号，「模块」→「模块版本」）、删掉「阻断后台超时重启」开关（核心能力常开）、新增「阻断重启提示 Toast」、重新扫描不再关面板；`1.0.0 (1)` | **`14`** |

## 维护须知（下次动这个工程时）

1. **改挂钩点**：只改 `Targets.TARGETS`，按 `docs/01` §3 的填表指南（`observe/skip/force` 三个工厂方法）。
2. **加/删表项**：同步改 `verify.py` §7 的期望项数（现在是 **6**）与 `docs/09` 里的文案数字；
   加/删开关则同步改 `ModulePrefs.KEYS/DEFAULTS` 与 `docs/11` §3（现在是 **3** 个；核心能力不设开关）。
3. **别写非静态内部类**：build-tools 34 的 d8（R8 8.2.2）解析 `A$B$C` 会内部 NPE ——
   全部用 `static final class`（这是被真机构建毒打出来的规矩，见 `01` §10.1-2）。
4. **要恢复某条实验性开关**：照 `docs/12-cleanup.md` §5 的三步配方（加常量 → 加表项 → 同步自检）。
5. **改完必须重建**：`.\scripts\build.ps1 -Clean`，看到 `PASS：182/182` 才算「改动进包了」。
6. **升版本号时 versionCode 只能加**：正式版从 1 起，下一个版本是 `1.0.1 (2)` 或 `1.1.0 (3)`；
   再归零会让手机上已装的版本装不回去（见 `docs/14` §1）。
7. **工具目录只读**：`C:\Tools\Lsposed` 与 `C:\Tools\platform-tools` 里**不许写任何文件**
   （adb 重定向、screencap、apktool 输出、临时脚本一律写到本项目的 `cache/`、`logs/`、`output/`）。
   详见 `docs/04-tool-library.md` §铁律。
