---
project: hzpt-ridecode
created: 2026-12-07
updated: 2026-12-07
status: active
summary: 1.3.0 观测版（TRACE）——只用日志把「退回首页」的真实出口抓出来；不改任何行为
env: Windows 11 / JDK 21 / LSPosed API 102 + legacy 双入口 / 无 Gradle 构建
---

# 1.3.0 观测版（TRACE）：把「退回首页」的真实出口抓出来

产物：`output\HZPT-RideCodeFix-1.3.0.apk`（60.8 KB，sha256 `b8596602…d792`，versionCode 5）

---

## 1. 为什么这一版必须是「观测版」

用户导出的 LSPosed 日志（`logs\lsposed-20261207-1103\log\modules_2026-12-06T20-04-33.398362.log`，
3.4 MB，两轮 pid 22413 / 23980）给出了一个非常明确的事实：

| 事实 | 日志证据 |
| --- | --- |
| 注入成功 | `inject: [1/3] ContextWrapper#attachBaseContext 已挂钩` / `[2/3]` / `[3/3]` |
| A 层挂钩成功 | `target A.event.expiry => 已挂钩 (CarYardsActivity#onEventMainThread(ib.z))` |
| B 层挂钩成功 | `target B.sdk.1006 => 已挂钩 (AYardPassFragment$d#onError(cn.yimatong.bean.Req))` |
| 扫描健康 | `scan: rounds=1 processed=10 hooked=5 missingRequired=0 disabled=4` |
| T1-C 自愈可用 | `T1-C: 自愈链路自检完成 —— 5/5 可解析` |
| 弹窗「显示」过 | `popup: 门控 first=true stampChanged=true …` → `popup: 已显示扫描结果弹窗` |
| **A/B 从未被调用** | 整份日志里 `A:` / `observed` / `session refresh` **一条都没有** |

**结论**：不是「挂钩没挂上」，而是「挂钩的那条路**根本没被走到**」。
也就是说我们此前关于 `SDKErr1006 → ib.z(true) → CarYardsActivity#onEventMainThread → finish()`
的假设**不是这条故障的成因**（至少这次不是唯一成因）。

在抓到真实出口之前继续加「修复性」代码，等于继续猜。所以 1.3.0 的目标只有一个：

> **先用栈和时序把事实钉死，再改代码。**

本版纪律（都已机器化保证）：

- A/B 保持现状（默认开，行为一字未改）；C/D/E/F 仍然关闭；
- 观测层**没有** `beforeSkip` 实现（父类默认 `false`），`after` 永远返回 `KEEP`
  → **不可能**短路、不可能改返回值、不可能拦截 `finish()`；
- 每个入口自己 `try/catch`，失败只记一行 WARN 并放行；
- 追踪点找不到只记 `MISSING` 并继续安装，绝不中断。

---

## 2. 追踪点清单（全部默认 ON，`Targets.ENABLE_TRACE`）

代码位置：`src\java\com\hzpt\ridecode\Targets.java` 的 `TRACE_POINTS`；安装与钩子体在 `Trace.java`。

| # | id | 追踪点（类#方法） | 记录什么 | 想回答的问题 |
| --- | --- | --- | --- | --- |
| 1 | `T.act.onCreate` | `CarYardsActivity#onCreate(Bundle)` | 进入时刻 + `getIntent()` 的 action/component/data/flags/extras(key+类型) + **12 帧业务栈** | 快捷方式是**直接**把码页拉起来，还是被别的页面带进来的？ |
| 2 | `T.act.onResume` | `CarYardsActivity#onResume()` | 可见时刻 | 页面到底让用户看到了多久 |
| 3 | `T.act.onStart` | `CarYardsActivity#onStart()` | 时刻 | 与 onResume 配对，判断是否卡在启动中 |
| 4 | `T.act.onStop` | `CarYardsActivity#onStop()`（声明在 `BaseMvpActivity`，沿父类链挂钩 + instance 过滤） | 离开时刻 | 页面何时失去可见性 |
| 5 | `T.act.onDestroy` | `CarYardsActivity#onDestroy()` | 销毁时刻 | 与 #13 配对：被 finish 还是被系统回收 |
| 6 | `T.act.d5` | `CarYardsActivity#d5()` | 调用时刻 + 耗时 | 会话/登录前置链是否被跑（静态看它走不到 `C0()`，见 §3） |
| 7 | `T.act.X4` | `CarYardsActivity#X4()Z` | 返回值 | `user_id==0`（需要登录）到底是 true 还是 false |
| 8 | `T.act.e5` | `CarYardsActivity#e5(I)V` | 入参 | 切到了哪张卡/哪种码 |
| 9 | `T.act.onNewIntent` | `CarYardsActivity#onNewIntent(Intent)` | Intent 摘要 | 3.5.14 没这个方法；一旦出现说明 App 改了启动方式（见下） |
| 10 | `T.main.onCreate` | `MainActivity#onCreate(Bundle)` | 时刻 + Intent 摘要 + **12 帧栈** | 「回首页」的**时刻**与**发起者** |
| 11 | `T.splash.onResume` | `SplashActivity#onResume()` | Intent 摘要 | 快捷方式是否被 Splash 接走（两种完全不同的成因） |
| 12 | `T.home.C0` | **`mb.h#C0()`** | **12 帧业务栈** | ★ **谁调了「回首页」门面** |
| 13 | `T.sys.finish` | `Activity#finish()`（**所有 `com.dtchuxing.*` Activity 都记**） | 类名 + **12 帧业务栈** | ★ **谁 finish 了页面**（不限于 CarYardsActivity） |
| 14 | `T.sys.onDestroy` | `Activity#onDestroy()`（同样按 `com.dtchuxing.` 前缀过滤） | 类名 + 时刻 | 先 `finish` 后 `onDestroy` = 被代码结束；只有 `onDestroy` = 被系统回收 |
| 15 | `T.sdk.init` | `OneCard#init(InitParams, OnInitListener)` | 调用次数 + token 尾 4 位（脱敏）+ 耗时 | 会话有没有被重建、重建用的是哪个 token |
| 16 | `T.sdk.checkToken` | **`c.a#a(String)Z`** | token 尾 4 位 + 返回值 | ★ 1006 判定点：`false` 就是 KeyBean 缺失或 token 错配 |
| 17 | `T.yard.t3` | `AYardPassFragment#t3()` | 调用序 + 耗时 | 取码阶梯的第 1 步 |
| 18 | `T.yard.b4` | `AYardPassFragment#b4()` | 调用序 + 耗时 | 第 2 步（getQrCodeStatus） |
| 19 | `T.yard.N4` | `AYardPassFragment#N4()` | 调用序 + 耗时 | 第 3 步（getQrCode） |

### 2.1 日志格式与节流

```
TRACE: #000012 T.home.C0 => mb.h#C0() ENTER t=+3812ms
TRACE: #000012 T.home.C0   at com.dtchuxing...Xxx#yyy(Foo.java:123)
TRACE: #000012 T.home.C0   at ...
```

- 所有追踪行统一前缀 `TRACE:`，后面跟**全局发生顺序号**（`AtomicInteger`，6 位补零），
  同一个事件的所有行（入口行 + intent 行 + 栈帧行）用**同一个序号**，便于整块捞出来。
- `t=+Nms` 是进程内相对时间（`Trace` 类首次被加载为 0 点）；`dt=Nms` 是本次调用耗时。
- 每个点**首次命中打完整签名**，之后打一行简写；热点节流：栈点前 10 次 + 每 10 次，
  普通点前 20 次 + 每 20 次。**异常（`THROW` 行）每次都打，不受节流影响。**
- **v1.4.0 把节流分成三档**（`Targets.TR_FIRST_ONLY` / `TR_ALWAYS` / 默认）：
  - `T.act.onCreate` / `T.act.onResume` / `T.act.onStart` / `T.act.onStop` → **只打首次**
    （页面起落是一次性事实，1.3.0 里这几行吃掉了绝大部分日志体积）；
  - `T.sys.finish` / `T.home.C0` / `T.sdk.checkToken` → **每次必打**（真凶级低频事件，
    漏一次就断证据链）；
  - 其余点仍按上面的 10/20 节流。19 个追踪点本身一个都没少。
- v1.4.0 新增一条**业务侧**打点（不是追踪点，但共用同一时间轴）：
  `TRACE: #000123 T.bg.restart suppressed top=CarYardsActivity t=+…ms`
  —— T1-G 阻断「后台超时重启」时补的，见 `07-root-cause-background-restart.md`。
- 栈只保留 `com.dtchuxing.` / `com.hzpt.` / `cn.yimatong.` 开头的帧，最多 12 帧，
  并跳过栈顶的反射/本模块机器帧。
- token 一律脱敏：`***abcd(len=32)`；Intent extras **只打 key + 类型，不打值**。

---

## 3. 静态已确认：`d5()` 里的 `mb.h#C0()` 是死路

这一节是**静态结论**（不是本次日志推出来的），写在这里是为了避免后续重复劳动。
代码位置均可在 `cache\apktool-full\` 里复核。

`CarYardsActivity#d5()`（`smali_classes5/.../CarYardsActivity.smali:532-570`）：

```
just(X4())                       ← X4() = mb.k.b().d()（:506-518）
  .flatMap(oa.d → b5)            ← b5(Boolean)：smali:290-327
  .filter(oa.e → c5)             ← c5(Boolean)：smali:329-342（恒等谓词）
  .subscribe(CarYardsActivity$a) ← a#onNext(Boolean)：CarYardsActivity$a.smali:42-61
```

- `b5(Boolean)`：
  - `true` → `mb.h#x0()` 再 `map(ae.g)`（`ae/g.smali`：取 `xb/r.b()Z` 转 `Boolean`）；
  - `false` → 直接 `just(TRUE)`。
- `filter(c5)` 是**恒等谓词**，`Filter` 只放过 `true`；
- `a#onNext` 只在 `p1 == false` 时调 `mb.h#C0()`（`CarYardsActivity$a.smali:54-57`，`if-nez p1` 才 `C0()`）。

两条分支合起来：

| `X4()` | `b5` 发出 | `filter` 结果 | `onNext` 收到 | 会不会 `C0()` |
| --- | --- | --- | --- | --- |
| `true`（需要登录） | `ae.g` 映射后的布尔；若为 `false` 被过滤掉 | 只有 `true` 通过 | `true` | **不会** |
| `false`（已登录） | `TRUE` | 通过 | `true` | **不会** |

→ **`d5()` 永远不会走到 `mb.h#C0()`**。所以「回首页」另有其人（别的 `C0()` 调用方、
或者 `finish()` 直接结束页面、或者根本不是 `C0()` 这条路），而**只有栈能给出可信答案**。

> 追踪点 #6/#7 留在这里的作用是「在真机上证伪」：如果日志里 `T.act.X4 RETURN true` 之后
> 紧跟着 `T.home.C0`，那说明我们的静态结论错了 —— 那时栈会立刻告诉我们是从哪条调用进来的。

另外一条静态事实（与 §3 相关）：`CarYardsActivity` **没有** `onNewIntent`（3.5.14），
清单也没给它声明 `launchMode` → 默认 `standard`，`CLEAR_TOP` 只会重建，不会复用旧 intent。
所以追踪点 #9 沿父类链找到的是框架的 `Activity#onNewIntent(Intent)`（**会显示 ok，不是 MISSING**），
它只在 `CarYardsActivity` 真的收到新 Intent 时才打日志 —— 那本身就是一条强证据。

---

## 4. 用户操作步骤（复现一次就够）

1. LSPosed 里装上 `output\HZPT-RideCodeFix-1.3.0.apk`（覆盖安装旧版即可），
   模块开关保持**打开**（作用域自 1.1.1 起由模块静态声明，不用手动勾选）。
2. **强停「杭州公共交通」**（设置 → 应用 → 强行停止），然后：
   3. 打开 LSPosed 的日志记录（模块日志），再**点桌面「乘车码」快捷方式**。
4. 等到「退回首页」现象出现（或页面稳定下来）。
   期间如果看到两条 Toast（`HZPT 模块已注入 · …` 与 `HZPT 扫描 · A✅ B✅ C⚪ D⚪`），说明整条链路是活的。
5. 回到 LSPosed → 日志 → 导出，把日志文件发回来。

> 只需要一次。如果第一次没复现，就**强停 App 再点快捷方式**重复一次（不用重装模块）——
> 追踪点每次启动都会重新安装，日志会按 `TRACE:` 序号连着记录。

想要更省事的对照：`adb logcat -s HZPT`（有 adb 时）。

---

## 5. 日志里该找什么（三类行）

### ① 真凶：谁把页面送回首页

```
TRACE: #000xxx T.home.C0 => mb.h#C0() ENTER t=+NNNNms
TRACE: #000xxx T.home.C0   at com.dtchuxing.<某类>#<某方法>(File:行号)
TRACE: #000xxx T.home.C0   at ...
```

**出现 `T.home.C0` = 就是它。** 栈的第一帧就是调用者，把这一段（序号相同的所有行）发回来即可。

```
TRACE: #000yyy T.sys.finish => android.app.Activity#finish() ENTER …
TRACE: #000yyy T.sys.finish   at com.dtchuxing.<某类>#<某方法>(File:行号)
```

**`T.sys.finish` 的栈 = 谁结束了页面**（现在覆盖所有 `com.dtchuxing.*` Activity，
不再只盯 CarYardsActivity —— 实测里码页可能是被**别的类**结束掉的）。

配对读法：

| 日志形态 | 含义 |
| --- | --- |
| `T.sys.finish` → `T.act.onDestroy` | 页面被**代码**结束（真凶在上面那条栈里） |
| 只有 `T.act.onDestroy`，没有 `T.sys.finish` | 被系统/父页面回收，不是代码 finish |
| `T.home.C0` 且随后 `T.main.onCreate` | 「回首页」门面被调用 → 路由到首页 |

### ② 1006 判定：token 到底错在哪

```
TRACE: #000zzz T.sdk.checkToken => c.a#a(java.lang.String) ENTER …
TRACE: #000zzz T.sdk.checkToken token arg0=***abcd(len=32)
TRACE: #000zzz T.sdk.checkToken RETURN false EXIT t=+NNNms dt=0ms
```

- `RETURN false` = **1006 的直接证据**（`c/a.smali:3262` 的两个 `return false` 分支：
  `KeyManager.isExists(serverPubkey)` 为假 → KeyBean 缺失；或 `appToken != 传入 token` → token 错配）。
  此时再看 `T.sdk.init token …=***abcd` 是**哪个** token，两者一对比就能分清是「KeyBean 缺失」
  还是「KeyBean 里的 appToken 与当前 user_token 不一致」。
- `RETURN true` = 会话一致性没问题，1006 不是从这条判定点出来的（要从 `T.home.C0` / `T.sys.finish` 找）。

配套：`T.sdk.init` 出现**几次**、`t3 → b4 → N4` 的**调用序**，就是「取码阶梯」的时序。
若阶梯卡在 `t3` 之后没有 `b4`，说明 init 没成功；若 `b4` 之后没有 `N4`，说明状态查询没回来。

### ③ 入口与时序：快捷方式到底落在哪个 Activity

```
TRACE: #000001 T.splash.onResume  intent action=… comp=… flags=0x…
TRACE: #000002 T.act.onCreate     intent action=… comp=… extras(3)=[k1:String, k2:int]
TRACE: #000002 T.act.onCreate       at com.dtchuxing…（谁拉起的）
```

| 现象 | 成因 |
| --- | --- |
| 只有 `T.act.onCreate`（Splash 没出现） | **快捷方式直接拉起码页** —— 那故障就在码页自身（SDK 会话/1006/`finish`） |
| 先 `T.splash.onResume` 再 `T.act.onCreate` | **被 Splash 接走**再跳码页 —— 那是启动链/Splash 的跳转逻辑，与码页无关 |
| `T.splash.onResume` 之后直接 `T.main.onCreate` | 快捷方式被 Splash **吃掉并重定向到首页** —— 这跟「码页跳首页」是两件事 |

完整扫描结果（当时 10 项；1.7.0 是 7 项，**1.8.1 起 6 项**）在日志里是 `SCAN:` 开头的多行（即使弹窗一次没显示出来也在）：

```
SCAN: 框架：modern · …
SCAN: ✅[T1-A] FOUND 跳过「信息已过期」事件退出
…
```

---

## 6. 构建与自检（2026-12-07，`.\scripts\build.ps1 -Clean`）

| 检查 | 结果 |
| --- | --- |
| 版本 | `io.github.winmerdx.ridecode` versionCode **5** / versionName **1.3.0**，minSdk 23 / targetSdk 33 ✅ |
| 产物 | `output\HZPT-RideCodeFix-1.3.0.apk`（62,269 B）✅ |
| sha256 | `b8596602bb54127c388e8e37f8a69e9fa05290a06a0cbdac56dbbacd1bdad792` |
| 模块类 | **22 个**（含 `Trace`、`Trace$TraceHook`、`Targets$TracePoint`）✅ |
> v1.5.0 复核：模块类已增至 **35 个**（`ScanPopup$SummaryToastTask` 已随 `ScanPopup` 删除，
> 新增 `ModulePrefs` / `ScanRunner` / `ScanDialog` 及其内部类），自检 **134/134 PASS**。
> 观测层（`TRACE:` / `SCAN:` 行）本身**一个字节都没改** —— v1.5.0 只重做了弹窗与门控。
| Xposed API 未进包 | `de.robv.*` / `io.github.libxposed.*` ClassDef = 0 ✅ |
| 新增字符串断言 | `TRACE:`、`SCAN:`、`mb.h`、`android.app.Activity`、`android.content.Intent`、`宿主提前销毁`、`观测点就绪`、`未就位` 等 ✅ |
| 新增精确断言 | `finish`、`C0`、`onResume`、`onStart`、`onStop`、`onDestroy`、`onNewIntent`、`getIntent`、`d5`、`X4`、`e5`、`b4`、`N4`、`init`、`com.dtchuxing.` ✅ |
| 自检总数 | `scripts\verify.py` **106/106 PASS** ✅ |

---

## 7. 这一版**不做**什么

- 不改 A/B 的判定逻辑、不改任何返回值、不拦 `finish()`；
- 不打开 C/D/E/F（当时 `ENABLE_C/D/E/F` 仍为 `false`；**v1.7.0 起这四条已整条删除**，
  见 `12-cleanup.md`）；
- 不新增「修复性」行为 —— 抓到真凶之前不加第二套猜测；
- 不改 MailMaster，不碰 adb/设备。

下一版（1.4.0）的输入 = 用户发回的这三类 `TRACE:` 行；那时候再决定动哪里。
