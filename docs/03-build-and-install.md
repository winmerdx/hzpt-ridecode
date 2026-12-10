---
project: hzpt-ridecode
created: 2026-12-07
updated: 2026-12-10
status: active
summary: 正式版（1.0.0）构建 / 安装 / 排错手册——一条命令重建并自检 182 项、LSPosed 与 npatch 两侧启用、日志前缀分类与判读、三步真机验证、三个开关与排错表
env: Windows 11 / PowerShell 7 / Python 3.11 / JDK 21 / %LSPOSED_TOOLS%=C:\Tools\Lsposed / 模块 1.0.0 (code 1)
---

# 03 · 构建与安装（正式版 1.0.0）

> 架构原理见 `01-architecture.md`；根因结论见 `07-root-cause-background-restart.md`；
> 本版改了什么见 `14-release-1.0.0.md`。本文只讲「怎么跑、怎么看、出错怎么办」。

**正式版产物**：`output\HZPT-RideCodeFix-1.0.0.apk`（99,465 B）
sha256 `86a1452ef563fa3bb17fb8f7defea62faa76a2b0f7b79ff98430c5206a789f0a`
自检 `scripts\verify.py` **182/182 PASS**。历史产物（内部迭代 1.0.0–1.8.1）在 `archive\builds-20261207\`。

> ⚠ **versionCode 归零**：正式版是 `1.0.0 (1)`，而手机上的内部迭代版最高到 `1.8.1 (12)`。
> Android 只认 versionCode 升级，所以**必须先卸载旧模块再装正式版**（§3）。

---

## 1. 前置条件

| 依赖 | 检查命令 | 期望 |
| --- | --- | --- |
| 工具库根目录 | `$env:LSPOSED_TOOLS` | `C:\Tools\Lsposed`（缺失时构建直接报错退出，不会回退到写死路径） |
| Python 3 | `python --version` | 3.8+（实测 3.11.8） |
| JDK 21 | `$env:JDK_HOME` 或 `C:\Program Files\Java\jdk-21` | javac / keytool 可用 |
| aapt2 / d8 / zipalign / apksigner | `$env:LSPOSED_TOOLS\tools.json` 里登记的路径 | build-tools 34.0.0（`android-14` 目录） |
| Xposed API jar | 同上 | `api\xposed-api-legacy-82.jar`、`api\libxposed\api-102.0.0.jar`、`interface-102.0.0.jar` |
| android.jar | 同上 | API 33（`android-13` 目录） |

首次在新机器上：`[Environment]::SetEnvironmentVariable('LSPOSED_TOOLS','C:\Tools\Lsposed','User')`，
或先执行 `. "$env:LSPOSED_TOOLS\env\set-tools-env.ps1"`。

---

## 2. 构建（一条命令）

```powershell
cd C:\Users\winmer\Documents\ds4pj\hzpt-ridecode
.\scripts\build.ps1 -Clean
```

它做的事：导出工具变量 → 跑 `scripts/build.py`（aapt2 → javac → d8 → 打包 → zipalign → 签名）
→ 自动跑 `scripts/verify.py`。**`verify` 不通过就 `exit 1`**，不会留一个「编译成功但内容不对」的包。

看结果的三个地方：

```
[PASS] ...            ← 逐项断言
PASS：182/182 项全部通过
=== BUILT ===  apk / size / sha256
```

常用变体：

| 命令 | 何时用 |
| --- | --- |
| `.\scripts\build.ps1` | 日常增量构建（不删 `cache\build`） |
| `.\scripts\build.ps1 -Clean` | 改过资源/manifest、删过类、或怀疑缓存脏了（**收尾改动一律用它**） |
| `.\scripts\build.ps1 -SkipVerify` | 只想要包（不推荐） |
| `python scripts\build.py --clean` | 单跑构建（需先导出 `$env:LSPOSED_TOOLS` 等变量） |
| `python scripts\verify.py` | 单跑自检（默认取 `output\` 里最新的 apk） |
| `python scripts\verify.py archive\builds-20261207\HZPT-RideCodeFix-1.6.0.apk` | 自检历史包（注意：1.6.0 会**红**在后续版本新增的反向断言上，属预期） |

> 沙箱提示：本机的 pwsh 不允许「管道捕获子进程输出」。要自己抓日志请用
> `Start-Process -RedirectStandardOutput <文件>`，不要用 `| Select-String`。

### 2.1 改版本号

**只改一处**：`scripts\build.py` 顶部

```python
MODULE_VERSION = "1.0.0"        # ← 改这里
MODULE_VERSION_CODE = "1"       # ← 和这里（Android 只认它升级，**只能加不能减**）
```

这个值是唯一来源：`BuildInfo.java`（代码里读）、`assets/build-info.txt`（包里可查）、
`aapt2 link --version-code/--version-name`（manifest）全部由它派生。
`verify.py` 断言 **badging 版本串 == build.py 的 MODULE_VERSION**、且产物文件名带该版本号，
所以「改了代码忘了改版本」「改了版本没重建」都会被挡住。

> 改了版本号 → 弹窗的 `lastShownStamp` 会变 → 目标 App 下次启动**必弹一次**（设计如此）。

### 2.2 产物

```
output\HZPT-RideCodeFix-1.0.0.apk          ← 交付物（output 里只留正式版）
output\HZPT-RideCodeFix-1.0.0.apk.sha256   ← 校验用
logs\build-<日期>-<时间>.out.txt           ← 构建全过程（含每条命令的具体参数）
logs\build-<日期>-<时间>.log               ← build.py 自己落的精简日志
logs\verify-<日期>-<时间>.out.txt          ← 自检报告（182 项）
cache\build\                               ← 中间产物（可随时删）
cache\debug.keystore                       ← 自签名密钥（**不要**提交/外传）
```

指纹核对：

```powershell
Get-FileHash output\HZPT-RideCodeFix-1.0.0.apk -Algorithm SHA256
# 应等于 output\HZPT-RideCodeFix-1.0.0.apk.sha256 里那一行
# 正式版：86a1452ef563fa3bb17fb8f7defea62faa76a2b0f7b79ff98430c5206a789f0a
```

> 每次重新构建 sha256 都会变（`BuildInfo.BUILD_STAMP` 是构建时刻），**大小几乎不变**；
> 只有「同一份源码 + 同一时刻」才会得到同一个 hash。

---

## 3. 安装

> 本工程**不碰设备**：不跑 adb install，不改设备状态。下面是给你手动执行的步骤。

```powershell
# 正式版 versionCode 归零（1），比手机上的内部迭代版（最高 12）小 —— 必须先卸载
adb uninstall io.github.winmerdx.ridecode
adb install output\HZPT-RideCodeFix-1.0.0.apk
```

> 不卸载直接 `adb install -r` 会得到 `INSTALL_FAILED_VERSION_DOWNGRADE`。
> 卸载只是移除模块本体，**目标 App 与它的数据不受影响**；但模块写在目标 App prefs 里的
> 三个开关会保留（`hzpt_ridecode.xml`），所以重装后开关状态还是你上次的选择。
> 换签名/换机时若提示 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，同样是先 `adb uninstall` 再装。

装完桌面**看不到图标**——这是设计（模块没有 launcher Activity），它只出现在 LSPosed / npatch 的模块列表里。
装完**强停一次目标 App** 再看效果（模块只在进程启动时注入）。

---

## 4. 在 LSPosed 里启用（modern 路径，走 libxposed API 102）

**只有两步**（作用域自 v1.1.1 起由模块静态声明，不用手动勾 App）：

1. **LSPosed 管理器** → 「模块」页 → 找到 **HZPT 乘车码修复** → **打开开关**。
   作用域一栏应已包含 **杭州公共交通**（APK 里带 `META-INF/xposed/scope.list` +
   `module.prop` 的 `staticScope=true`）。个别管理器不认 `staticScope` 时手动勾一次即可，只是兜底。
2. **强制停止目标 App** → 重新打开
   （`adb shell am force-stop com.dtdream.publictransit`）。

预期（两个即时信号）：

| 信号 | 内容 | 含义 |
| --- | --- | --- |
| **Toast**（立刻） | `HZPT 模块已注入 · modern/api102 · 1.0.0` | 注入真的成功了（**没 adb 也能看到**的那一条） |
| **弹窗**（首个页面起来约 1.2s 后） | 标题「方法扫描」，副标题 `模块 1.0.0 · LSPosed API 102` | 每一项的命中情况（正式版 6 项） |

> Toast 显示 `none/api0` = 框架后端没连上（等于没注入）；显示 `HZPT 注入失败：见日志` =
> 钩子装上了但 Bootstrap 崩了，堆栈在 LSPosed 模块日志里。

> LSPosed 走 modern 的唯一依据是 APK 里有 `META-INF/xposed/java_init.list`；
> 若弹窗显示 `legacy`，说明命中了 LSPosed 的兼容模式（老版本），两条路都能跑。

---

## 5. 在 npatch 里启用（legacy 路径，走 de.robv）

npatch 认 `assets/xposed_init`（→ `LegacyEntry`），不理 `META-INF/xposed/`。

1. 用 npatch 的常规流程把 `output\HZPT-RideCodeFix-1.0.0.apk` 作为模块注入目标 App
   （或把模块加进它的作用域列表，取决于版本/模式）。
2. 启动目标 App。预期弹窗副标题是 `legacy · XposedBridge/legacy …`。

**若 npatch 拒绝加载**（提示 API 版本不满足）：把 `src\AndroidManifest.xml` 里的
`<meta-data android:name="xposedminversion" android:value="102" />` 降到 `82` 重新构建。
该字段只影响 legacy 侧校验；modern 侧真正生效的是 `META-INF/xposed/module.prop` 的
`minApiVersion=102`，不受影响。

---

## 6. 看日志

```powershell
adb logcat -c
adb shell am force-stop com.dtdream.publictransit
adb logcat -s HZPT
# 然后手动打开目标 App，点桌面「乘车码」快捷方式
```

### 6.1 前缀分类（统一过，`logcat -s HZPT` 一眼分门别类）

| 前缀 | 谁打的 | 用来回答什么问题 |
| --- | --- | --- |
| `SCAN:` | 扫描结论 + 扫描流水线 | 挂上没有？本轮几项通过？每项 id 的结论是什么？ |
| `TRACE:` | 观测层（只读，19 点） | 谁进了码页、谁调了 `C0()`、谁 `finish()` 了页面 |
| `T1-A:` / `T1-B:` / `T1-G:` | 三个业务层 | 命中了吗？命中后为什么 skip / pass？ |
| `PROBE:` | 链路探针（`SplashActivity#onCreate`） | 「类解析→挂钩→弹窗」整条链路通不通 |
| `entry:` | 设置页入口注入 | 「模块设置」那一行插进去了吗？走的 A 还是 C？ |
| `panel:` | 模块设置面板 | 面板开没开、开关改没改 |
| `bootstrap:` / `inject:` / `login:` / `prefs:` / `toast:` / `dialog:` / `scan:` / `history:` / `env:` / `hook:` / `legacy:` / `modern:` | 系统级流水线 | 注入、登录态、偏好、Toast、弹窗、扫描线程、快照 |

### 6.2 一次正常冷启动的骨架（正式版 6 项）

```
HZPT: modern: 入口已加载 api=102 …
HZPT: inject: [1/3] android.content.ContextWrapper#attachBaseContext(android.content.Context) 已挂钩
HZPT: inject: [2/3] android.app.Instrumentation#callApplicationOnCreate(android.app.Application) 已挂钩
HZPT: inject: [3/3] android.app.Application#onCreate() 已挂钩
HZPT: inject: Context 捕获路径就绪 3/3（任一先到即触发 Bootstrap；互相隔离，互不牵连）
HZPT: bootstrap: backend=modern api=102 framework=LSPosed … main=true app=3.5.14/111
HZPT: prefs: scanPopupEnabled=true injectToastEnabled=true bgRestartToastEnabled=true
HZPT: TRACE: 观测点就绪 19/19（MISSING=0 ERROR=0）
HZPT: SCAN: target A.event.expiry => 已挂钩 (…CarYardsActivity#onEventMainThread(ib.z))
HZPT: SCAN: target B.sdk.1006 => 已挂钩 (…AYardPassFragment$d#onError(cn.yimatong.bean.Req))
HZPT: SCAN: target G.bg.splash.restart => 已挂钩 (mb.j#c())
HZPT: SCAN: target probe.splash.onCreate => 已挂钩 (…SplashActivity#onCreate(android.os.Bundle))
HZPT: env: …CarYardsFragment=true … mb.k=true
HZPT: login: 判定=已登录 级别=①mb.k#d() 依据=user_id!=0（d() 返回 false）
HZPT: dialog: 门控 first=… stampChanged=… force=false lastScanEmpty=… enabled=true stamp=1.0.0/1/111
HZPT: dialog: 已显示扫描弹窗（存活 12xx ms，attempt 1/3）
```

`scan: rounds=1 processed=6 hooked=6 missingRequired=0 disabled=0 ms=…` 是正式版的正常线
（6 项 = A 主项 + 2 个兄弟页 + B + G + PROBE；`A.event.expiry.doublebus` 已于内部版 1.8.1 删除）。

### 6.3 三层「起作用」时的判据行

```
# T1-A（出口拦截）
HZPT: T1-A: CarYardsActivity#onEventMainThread event.flag=true loggedIn=true -> skip finish() (原逻辑会 toast 过期并 finish)
HZPT: T1-A observed com…CarYardsActivity#onEventMainThread(ib.z) event.flag=true loggedIn=true (acting=skip) — 已登录 + 过期信号 → 不 toast、不 finish

# T1-B（生产点拦截）
HZPT: T1-B: AYardPassFragment$d#onError code="SDKErr1006" -> skip post ib.z(true) (原逻辑会投递过期事件并被 A 层/CarYardsActivity 消费)

# T1-G（阻断后台超时重启 —— 真凶修复）
HZPT: T1-G: 阻断后台超时重启 (top=CarYardsActivity, loggedIn=true, 原逻辑会 D1(true)→Splash→首页)
HZPT: TRACE: #000123 T.bg.restart suppressed top=CarYardsActivity t=+…ms
（同进程首次还会弹 Toast：已阻止后台超时重启（停留乘车码）；可在设置面板关掉「阻断重启提示 Toast」—— 只静音，阻断照做）
```

**放行也会留痕**，用来区分「钩子没命中」和「命中但条件不满足」：

```
HZPT: T1-A observed …T1-A A.event.expiry event.flag=true loggedIn=false (acting=pass) — 未登录态，放行原逻辑
HZPT: T1-G observed …top=MainActivity loggedIn=true (acting=pass) — 栈顶不是乘车码页 → 后台超时重启照原逻辑走
```

日志同时进 **LSPosed 模块日志**（管理器 → 日志），两条 sink 内容一致。

---

## 7. 三步真机验证（正式版推荐路径）

1. **装**：`adb uninstall io.github.winmerdx.ridecode` → `adb install output\HZPT-RideCodeFix-1.0.0.apk`；
   LSPosed 里开关保持**打开**；强停目标 App 再打开，确认 `SCAN:` 里 A/B/G/PROBE 全是 `已挂钩`。
2. **送后台放着**：等到**超过服务端阈值**（`show_splash_interval_time` 秒；不知道就按 ≥10 分钟），
   **别杀进程**。
3. **点桌面「乘车码」快捷方式** → 判据：**停在乘车码页并能出码**，且日志里有
   `T1-G: 阻断后台超时重启 (top=CarYardsActivity…)`（+ `T.bg.restart suppressed`）。
   若反而看到 `T.splash.onResume` / `T.home.C0`，说明还有别的出口 —— 把那一段整块贴回来。

补充判据：若碰到取码失败（1006），日志里应出现 `T1-B … skip post ib.z(true)`，
页面**不再**被踹回首页（1006 只拦不修：内部版 1.8.0 起没有「会话自愈」了，用户下拉刷新或重进页面即可重新取码）。

---

## 8. 开关清单

### 8.1 运行期开关（设置面板里可切，改完立刻生效）

| 开关 | 键（目标 App 的 prefs） | 默认 | 关掉会怎样 |
| --- | --- | --- | --- |
| 启动时扫描弹窗 | `scanPopupEnabled` | 开 | 不再自动弹；设置面板里的「重新扫描」照样能开 |
| 注入提醒 Toast | `injectToastEnabled` | 开 | 注入成功/失败不再弹 Toast（日志照旧） |
| 阻断重启提示 Toast | `bgRestartToastEnabled` | 开 | 阻断照做，只是不再弹「已阻止后台超时重启」 |

> **「阻断后台超时重启」不是开关**（v1.0.0 定稿）：模块的核心能力，装上就生效，没有关闭入口
> （`blockBgRestartEnabled` 已被删除，`verify.py` 有 3 条反向断言盯着）。

入口：目标 App「我的 → 齿轮（设置页）」里那一行 **「模块设置」**（`docs/11`）。

### 8.2 构建期常量（`src\java\com\hzpt\ridecode\Targets.java`，改完必须重建）

| 常量 | 默认 | 作用 |
| --- | --- | --- |
| `ENABLE_A` | true | T1-A 主项（出口拦截） |
| `ENABLE_A_SIBLINGS` | true | A 的 3 个兄弟页 |
| `ENABLE_B` | true | T1-B（生产点拦截，1006） |
| `ENABLE_G` | true | T1-G 阻断后台超时重启 |
| `ENABLE_PROBE` | true | 链路探针（只观察） |
| `ENABLE_TRACE` | true | 观测层 19 个追踪点（只观察） |

> `T2-C / T2-D / T2-F / T3-E` 四条实验层**已删除**（`ENABLE_C/D/E/F` 不存在了）。
> 需要恢复某一条时照 `12-cleanup.md` §5 的配方来。
> T1-G 若要临时关掉（只为复现原行为），只能把 `ENABLE_G` 改 false 重新构建 —— 这是刻意的：
> 核心修复不给运行时开关。

### 8.3 强制弹一次 / 关掉弹窗

- 强制下次启动弹：把 `scripts\build.py` 的版本号 +1 重建（`lastShownStamp` 变化 → 必弹），
  或临时在 `State` 里 `setForceShowNextLaunch(true)`。
- 关掉：设置面板里关「启动时扫描弹窗」，或直接写 prefs。

---

## 9. 排错表

| 症状 | 原因 | 处置 |
| --- | --- | --- |
| 构建报 `环境变量 LSPOSED_TOOLS 未设置` | 环境变量丢了 | 设 User 环境变量，或先 `. "$env:LSPOSED_TOOLS\env\set-tools-env.ps1"` |
| 构建报 `工具缺失: …` | 工具库被移动/改名 | 对照 `%LSPOSED_TOOLS%\tools.json` 的 key 与真实路径 |
| `d8` 崩，报 `Compiler internal error` / `NullPointerException … String.length()` | 有人把 libxposed jar 塞进了 d8 的 `--classpath`（或写了非静态内部类） | 见 `01-architecture.md` §10.1-2：d8 只给 legacy jar；内部类必须 `static final class` |
| `verify` 报「已删除层无残留」FAIL | 有人把已删层或已删的运行时开关加回来了 | 要么删掉，要么同步删 `verify.py` 里对应的反向断言（`12-cleanup.md` §5） |
| `verify` 报「TARGETS 项数不是 6」 | 改了目标表 | 改完同步改 `verify.py` §7 的期望值 + `docs/09` 的文案数字 |
| `verify` 报「模块类缺失」 | dex 解析或类名断言出错 | 先看 `logs\verify-*.out.txt` 的「定义类数」，为 0 说明 dex 没进包 |
| 装上了但 LSPosed 列表里没有 | 模块没被识别 | 确认 manifest 有 `xposedmodule=true`；确认 `java_init.list` 在 APK 根 |
| 管理器仍要求手动勾作用域 | 个别管理器不认 `staticScope=true` | 手动勾一次（兜底）；确认 APK 里有 `scope.list` |
| 开了 App 既没 Toast 也没弹窗 | 模块没被加载（未启用 / 没强停 / LSPosed 没跑） | 见 §8.3；确认模块开关是开的，强停重开 |
| 有 Toast 但显示 `注入失败：见日志` | 钩子装上了、Bootstrap 崩了 | LSPosed 日志里找 `bootstrap: 整体失败` 的堆栈 |
| 列表里有，但什么都不弹 | ①没强停过；②已弹过（stamp 未变 + 上轮扫描是好的）；③开关关了 | 强停重开；看 `dialog: 门控 …` 那一行的五个布尔 |
| 弹窗副标题 `框架：未连接 / none` | 模块没被加载 | 去 LSPosed 日志找模块加载记录 |
| 弹窗出现「⚠️ A/B 两层未命中」 | App 更新导致类/方法改名，或 `scope.list` 包名写错 | 对照弹窗「环境」行：五行全 ❌ = 没进对的进程；个别 ❌ = 结构变了，重跑分析更新 `Targets` |
| 弹窗某行 `⚪DISABLED` | 该层被构建期常量关掉了 | 正常现象；要开就改 `Targets.ENABLE_*` 后重建 |
| 弹窗某行 `⚠️OPTIONAL-MISSING` | 可选探针没找到（PROBE 之类） | 正常，不影响主修复 |
| 弹窗 `登录态：未登录` 但仍想验证 A 层 | A 层只在已登录时拦（未登录时跳首页是正确的） | 先在 App 里登录再复现 |
| 日志有 `acting=skip` 但页面还是跳走了 | 还有第三个出口（不是 A/B/G 这条路） | 看 `TRACE: T.sys.finish` / `T.home.C0` 的栈，把整块贴回来；**不要**再用「置空回首页」那种危险开关（T3-E 已删除） |
| `adb logcat -s HZPT` 什么都没有 | 模块没被加载 / 过滤规则吃掉 | 先 `adb logcat` 里宽松搜 `HZPT`，再确认模块已启用 |
| 日志 `inject: [1/3] … 挂钩失败` | 该设备的 `ContextWrapper#attachBaseContext` 被壳重写 | **正常可忽略**：`[2/3]` / `[3/3]` 会兜住 |
| 三条都是 `挂钩失败` + `0/3` | 框架/API 与该签名不兼容 | 把三行 ERROR 原文贴出来（方法名 + 异常类型） |

---

## 10. 回滚 / 卸载

```powershell
# 回滚到内部迭代版（注意：内部版 versionCode 1–12 都**大于**正式版的 1，可直接覆盖安装；
# 反过来「从内部版装回正式版」必须先 uninstall。签名在 cache\debug.keystore，丢了只能卸载重装）
adb install -r archive\builds-20261207\HZPT-RideCodeFix-1.8.1.apk

# 卸载模块（目标 App 不受影响，只是不再注入）
adb uninstall io.github.winmerdx.ridecode

# 目标 App 里残留的状态文件（可留可删；删了等于「首次安装」，下次启动会再弹一次）
# 需 root 或 run-as：/data/data/com.dtdream.publictransit/shared_prefs/hzpt_ridecode.xml
```

---

## 11. 一句话备查

```powershell
# 重构建 + 自检（应看到 PASS：182/182）
.\scripts\build.ps1 -Clean
# 装（正式版 versionCode=1，旧版必须先卸载）
adb uninstall io.github.winmerdx.ridecode; adb install output\HZPT-RideCodeFix-1.0.0.apk
# 看（按前缀分类：SCAN:/TRACE:/T1-*/entry:/panel:）
adb logcat -s HZPT
# 填表 / 改构建期开关（改完必须重建）
notepad src\java\com\hzpt\ridecode\Targets.java
```

一句话记法：**弹窗看「挂上没有」，`SCAN:` 看结论，`T1-*` 看「命中后为什么 skip/pass」，
运行期开关在设置面板（`ModulePrefs`，只有三个「说不说」类开关）、构建期开关在 `Targets.ENABLE_*`。**

---

## 附录 A：历史版本要点（正式版只保留结论，细节见各版文档与 `archive\builds-20261207\`）

| 版本 | 一句话 | 细节 |
| --- | --- | --- |
| 内部 1.0.0 / 1.1.0 | 目标表 + 分层钩子落地；1.1.0 真机**完全没生效**（`Application.getDeclaredMethod("attachBaseContext")` 必抛） | `01` §4.1 |
| 1.1.1 | 三路隔离的 Context 捕获 + 作用域静态声明 + 注入 Toast | `01` §4、`03` §3 |
| 1.2.0 | ~~T1-C 会话自愈~~（**内部版 1.8.0 已整层删除**，见 `13`） | `05`、`13` |
| 1.3.0 | 观测版（TRACE 19 点）：证明 A/B 那两条路**从未被走到** | `06` |
| 1.4.0 | 真凶定论 + T1-G（`mb.j#c()` 后台超时重启抑制） | `07` |
| 1.5.0 | 界面/偏好层重构：`ModulePrefs` + `ScanRunner` + `ScanDialog`（旧 `ScanPopup` 删除） | `09`、`11` |
| 1.6.0 | 设置页入口 + 「模块设置」面板 + 跨进程扫描快照 | `10` §9、`11` |
| 1.7.0 | **收尾清理**：删掉 T2-C/T2-D/T2-F/T3-E 与全部死代码；项数 11→7；APK −4 KB | `12` |
| 1.7.1 | **去色条**：两个窗口顶部 4dp 色条移除；纯视觉，行为零改动；versionCode 10 | `09` §4、`11` §1 |
| 1.8.0 | **删 T1-C**：会话自愈整层移除（真机从未触发 + 成因假设错误）；模块类 80→74、APK −8 KB | `13` |
| 1.8.1 | **删双码页哨兵**：扫描项 7→6，弹窗不再有「另有 1 项可选未命中」 | `13` §7 |
| **1.0.0** | **对外正式版（编号归零）**：面板精简（删副标题/状态/后端/扫描详情/括号，「模块」→「模块版本」）、删掉「阻断后台超时重启」开关（核心能力常开）、新增「阻断重启提示 Toast」、重新扫描不再关面板（关掉扫描弹窗回到面板并刷新「最近扫描」）；`1.0.0 (1)` | **`14`** |
