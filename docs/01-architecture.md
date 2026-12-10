---
project: hzpt-ridecode
created: 2026-12-07
updated: 2026-12-07
status: active
summary: LSPosed 模块架构说明——双入口原理、注入时序 v1.1.1（三路 Context 捕获）、作用域静态声明、扫描弹窗语义、状态存储、无 Gradle 构建流水线、分层挂钩点与默认策略、自检结果；附 v1.1.0 完全没生效的根因复盘与 v1.8.0 删除 T1-C 的理由
env: Windows 11 / JDK 21 / build-tools 34.0.0 / android.jar API 33 / LSPosed API 102 (libxposed) + legacy de.robv
---

# 01 · 架构说明

> 本文讲**框架层 + 挂钩点**。「怎么重新构建 / 怎么装 / 怎么看日志」→ `03-build-and-install.md`。
> 逆向依据（行号、smali 片段、已证伪清单）→ `02-analysis.md`；
> 1006 的成因分析 → `05-session-refresh.md`（其中的 T1-C 施工图**已废弃**，见 `13-drop-t1c.md`）。

---

## 1. 产物

| 项 | 值 |
| --- | --- |
| APK | `output\HZPT-RideCodeFix-1.2.0.apk` |
| 大小 | 49,981 bytes（48.8 KB） |
| SHA-256 | `afff5db6c79d9bcf22905d7c21b6159681110c8b74e5cf1160833cd36d539f98` |
| 包名 | `io.github.winmerdx.ridecode` |
| versionCode / versionName | `4` / `1.2.0` |
| minSdk / targetSdk | 23 / 33 |
| 目标 App | `com.dtdream.publictransit`（111 / 3.5.14） |
| 作用域 | **静态声明**：`META-INF/xposed/scope.list` + `staticScope=true`（用户不再手动勾选） |
| 签名 | 自签 debug keystore（`cache\debug.keystore`，别名 androiddebugkey） |

模块**没有 Activity、没有 launcher 图标入口**——需求是「不写模块 App 界面」。
LSPosed / npatch 的模块列表只需要 `包名 + label + icon + xposed meta-data`，不需要可启动组件。

---

## 2. 模块结构

```
                    ┌──────────────────────── APK (单 dex) ────────────────────────┐
  LSPosed 2.2.x ───► META-INF/xposed/java_init.list ──► ModernEntry (XposedModule)   │
  npatch/旧框架 ───► assets/xposed_init ─────────────► LegacyEntry (IXposedHookLoadPackage)
                    │                        │                    │                  │
                    │                        └──────┬─────────────┘                  │
                    │                     HookApi.installLegacy / installModern       │
                    │                               ▼                                │
                    │                    ┌────────────────────┐                      │
                    │                    │ HookApi (门面)      │  ← 唯一碰框架 API 的类 │
                    │                    │ ├ LegacyBackend     │  (de.robv)           │
                    │                    │ └ ModernBackend     │  (libxposed)         │
                    │                    └─────────┬──────────┘                      │
                    │                              ▼                                 │
                    │                        Injector (幂等守卫 + 进程过滤)             │
                    │                              ▼                                 │
                    │              Application.attachBaseContext / onCreate           │
                    │                              ▼                                 │
                    │                          Bootstrap.run()                       │
                    │        ┌───────────────┬─────┴────────┬──────────────┐         │
                    │        ▼               ▼              ▼              ▼         │
                    │  ScanDialog.install  ModulePrefs    Hooker.scan   Notifier     │
                    │  (Activity.onResume)  .install       (TARGETS)     (Toast)      │
                    │        │               │              │                        │
                    │        │               │        ScanReport ──► Log(HZPT)        │
                    │        │               │              │                        │
                    │        ▼               ▼              ▼                        │
                    │   Dialog(卡片)   ←  ScanRunner ← 逐项回调（60~90ms 节奏）        │
                    │        │               │                                       │
                    │        └───────────────┴──► State / ModulePrefs（目标 App prefs） │
                    └────────────────────────────────────────────────────────────────┘
```

源码全部在 `src\java\com\hzpt\ridecode\`，**19 个手写类** + 1 个构建期生成类（v1.5.0 删掉 `ScanPopup`、新增 `ModulePrefs` / `ScanRunner` / `ScanDialog`）：

| 文件 | 职责 | 是否碰框架 API |
| --- | --- | --- |
| `ModernEntry.java` | `extends XposedModule`；`onModuleLoaded` 发布 this 给 HookApi，`onPackageLoaded` 转调 Injector | 是（libxposed） |
| `LegacyEntry.java` | `implements IXposedHookLoadPackage`；只做转调 | 是（de.robv） |
| `HookApi.java` | **唯一门面**：hookMethod/hookAllMethods/log/apiVersion/frameworkName/Version + 两个后端实现 | 是（两套） |
| `Injector.java` | 幂等守卫 + 包名/进程过滤 + **三路隔离的 Context 捕获**（v1.1.1，见 §4） | 否 |
| `Bootstrap.java` | Application 起来后的主流程（装弹窗入口、装偏好、扫目标表、环境探针、排补扫、记录扫描健康度） | 否 |
| `Targets.java` | **目标表**（终版 6 项：A 主项 + 2 兄弟页 + B + G + PROBE）+ 构建期开关常量 + 环境探针清单 | 否 |
| `HookImpl.java` | **业务钩子体**（v1.1.0）：T1-A / T1-B / T1-G 三个 before 短路的判断与日志（T3-E 已于 v1.7.0、T1-C 已于 v1.8.0 删除，见 `12-cleanup.md` / `13-drop-t1c.md`） | 否 |
| `LoginState.java` | **登录态三级降级判定**（v1.1.0 新增）：`!mb.k#d()` → prefs token → 兜底已登录 | 否 |
| `Notifier.java` | **注入结果的即时 Toast**（v1.1.1 新增）：成功/失败各一条，没 adb 也能确认「模块活着」 | 否 |
| `Hooker.java` | 按表反射查找 + 挂钩 + 去重 + 观察日志 + 结果写表；`beforeSkip` 转给 HookImpl；**v1.5.0 支持逐项回调 `scan(cb)`** | 否 |
| `ScanReport.java` | 扫描结果模型 + 单例 + 人类可读文本；**v1.5.0 每项多了原因码与建议** | 否 |
| `ScanRunner.java` | **v1.5.0 新增**：可观察的扫描流（后台线程 + 主线程派发 + `Summary` + 代数作废） | 否 |
| `ScanDialog.java` | **v1.5.0 新增**：纯代码自绘卡片的扫描弹窗（扫描中 / 完成两个状态），替换 v1.4.0 的纯文本 `AlertDialog` | 否 |
| `ModulePrefs.java` | **v1.5.0 新增**：四个运行时偏好的唯一存储层（≤500ms 缓存 + 首次运行写默认值） | 否 |
| `State.java` | 目标 App prefs 读写（installId / lastShownStamp / 扫描健康度；弹窗开关已委托 ModulePrefs） | 否 |
| `Log.java` | 双 sink 日志（logcat + 框架日志，tag `HZPT`） | 否（经 HookApi） |
| `BuildInfo.java` | 构建期生成：版本号 + 时间戳（BuildConfig 等价物） | 否 |

`inject` 侧零 framework 依赖是刻意的：除入口与 HookApi，没有任何类 import
`de.robv.*` 或 `io.github.libxposed.*`。这一点由 `scripts\verify.py` 的第 3 项机器检查兜住
（现在断言 **35 个模块类**——含 `Notifier$ToastTask`、`ScanRunner$Summary`、`ScanDialog$Ui`
等内部类——全部在包内；另有反向断言：**旧 `ScanPopup` 的类定义与类型引用都必须为 0**）。

> **v1.5.0 的一条构建纪律（踩过）**：build-tools 34 的 d8（R8 8.2.2-dev）解析
> **非静态内部类**（带 `this$0`，且外层本身也是嵌套类）会内部 NPE
> （`Cannot invoke "String.length()" because "<parameter1>" is null`）。
> 最小复现：`A{B{非静态 C}}` → `A$B$C.class` 必崩。所以本模块**一律用具名静态嵌套类**，
> 新代码不要写非静态内部类（也别指望匿名类能绕开，语义相同）。

---

## 3. 双入口原理（同一个 APK 里两套）

### 3.1 两套描述符，各取所需

| 描述符 | 内容 | 谁读它 |
| --- | --- | --- |
| `assets/xposed_init` | `io.github.winmerdx.ridecode.LegacyEntry` | npatch / 旧框架：按 legacy 加载 |
| `META-INF/xposed/java_init.list` | `io.github.winmerdx.ridecode.ModernEntry` | LSPosed 2.2.x：按 libxposed API 102 加载 |
| `META-INF/xposed/module.prop` | `minApiVersion=102 / targetApiVersion=102 / **staticScope=true** / exceptionMode=protective / autoHotReload=false` | LSPosed：声明 API 等级与作用域策略 |
| `META-INF/xposed/scope.list` | 一行一个作用域包名：`com.dtdream.publictransit`（v1.1.1 新增） | LSPosed：`staticScope=true` 时**由模块静态声明作用域**，管理器不再要求用户挑应用 |
| `AndroidManifest.xml` meta-data | `xposedmodule=true`、`xposeddescription=@string/...`、`xposedminversion=102`、`xposedscope=@array/xposedscope` | 所有管理器的模块列表与作用域提示 |

`module.prop` 与 `java_init.list` 的内容**逐字对齐**本机已验证的参考实现
（`MailMaster\gradle-app\app\src\modern\resources\META-INF\xposed\`），没有自行发明字段。
关键点：`module.prop` 必须**全 ASCII**，因为 `java.util.Properties.load()` 用 ISO-8859-1 解码，
里面写中文会变成乱码（校验脚本第 5 项专门测这一条）。

**作用域为什么要两条路径都写（v1.1.1）**

用户反馈「启用模块后还得自己找到这个 App 手动勾选，不方便」。作用域在两套框架里是两个不同的机制，
只写一条必然有一边不生效：

| 路径 | 机制 | 覆盖谁 | 本模块的落地 |
| --- | --- | --- | --- |
| **modern** | `META-INF/xposed/module.prop` 的 `staticScope=true` + `META-INF/xposed/scope.list` | LSPosed 2.2.x（libxposed / modern） | 两者都加了；参考实现的原话是 *"flip to true and ship scope.list"* |
| **legacy / npatch** | `AndroidManifest.xml` 的 `xposedscope` → `@array/xposedscope` | npatch、旧框架 | `res/values/arrays.xml` 里原有那条**保留**（曾是唯一手段，现在负责 legacy 侧） |

`scope.list` 的格式就是**一行一个包名**（末尾一个 `\n`），和参考实现 Sesame-M 的
`scope.list`（`com.eg.android.AlipayGphone`）逐字同构。`build.py` 会把
`src\META-INF\xposed\` 下**所有文件**自动写到 APK 根，所以三个描述符永远同目录；
`verify.py` 追加断言：三件套都在 APK 根、`scope.list` 含目标包名、`module.prop` 的
`staticScope=true`、两个文件全 ASCII。

### 3.2 为什么必须两套都在

LSPosed 判定「这是不是 libxposed 模块」的依据只有一条：**`META-INF/xposed/java_init.list` 是否存在**。
一旦存在，它就按 modern 走，并且**不再向模块提供 `de.robv` 桥**
（参考实现实测：`legacy bridge present = false`，legacy 入口会 `NoClassDefFoundError`）。
反过来，npatch 只认 `assets/xposed_init`，它那条路径上根本没有 libxposed 类。
所以「一个 APK 两个入口」是唯一能让两侧都活的形态。

### 3.3 两个入口的类加载隔离

两套框架的类同时出现在同一个 dex 里，风险是：modern 进程里 `de.robv` 缺失时，
如果某个**共享类**的常量池里出现 `de.robv` 类型，加载/校验它就可能炸。

隔离手段（三层）：

1. **两个入口各管一条线**：`LegacyEntry` 只 import de.robv，`ModernEntry` 只 import libxposed。
2. **门面只 `new` 对应后端**：`HookApi.installLegacy()` 里才出现 `new LegacyBackend(...)`，
   `installModern()` 里才出现 `new ModernBackend(...)`。ART 按方法惰性解析，
   没走到那一行就不会去解析另一套类型。
3. **门面签名不含框架类型**：`installModern(Object moduleInterface, ...)` 用 `Object` 传实例、
   在 `ModernBackend` 内部强转。这样即使某个后端整体缺失，门面的方法签名也不会触发解析。

三层里任何一层单独都不够，合起来才是「两套 API 同包不互相拖累」。

### 3.4 两边都被调用怎么办

LSPosed 双描述符、npatch 兼容层、热重载后的二次分发，都可能让两个入口在**同一进程**里都跑一遍。
`Injector` 用一个 `static AtomicBoolean`（CAS）挡第二次：

```java
if (!INSTALLED.compareAndSet(false, true)) { Log.i("已注入过，忽略重复调用"); return; }
```

第二次直接返回，不重复挂钩 —— 否则观察类钩子日志翻倍、改写类钩子出现「谁最后设的算谁」。

---

## 4. 注入时序 v1.1.1（三路隔离的 Context 捕获）

```
框架加载模块
  │
  ├─ (modern) ModernEntry.onModuleLoaded ──► HookApi.installModern(this)   ← 先有日志通道
  │            onPackageLoaded ───────────► Injector.install(cl, pkg, proc)
  └─ (legacy) LegacyEntry.handleLoadPackage ► HookApi.installLegacy(...) → Injector.install(...)
                                              │
                     ┌────────────────────────┘
                     ▼
        Injector.install
          ├─ pkg != com.dtdream.publictransit ? 静默返回（不在别人进程里留日志噪音）
          ├─ CAS 失败 ? 立刻返回（幂等）
          └─ installContextHooks：三条路**各自 try/catch**，失败只跳过那一条
             （返回成功条数；0 条才记一条 ERROR，绝不抛出去）
                     │
        ┌────────────┴─────────────────────────────┬───────────────────────────┐
        ▼ [1/3]                                    ▼ [2/3]                     ▼ [3/3]
 ContextWrapper#attachBaseContext(Context)  Instrumentation#             Application#onCreate()
 （Application/Activity/Service               callApplicationOnCreate      （兜底；onCreate 确实
   共同父类，getDeclaredMethod 合法）          (Application)                声明在 Application 上）
        │ before                                  │ after                     │ after
        ▼                                         ▼                           ▼
 第一次有效 Context 落定（CAS）            onApplicationReady(ctx)     onApplicationReady(ctx)
 + 2s 兜底定时器                          → Bootstrap.run（幂等）      → Bootstrap.run（幂等）
 + Notifier.injected（成功 Toast）                                        │
        └──────────────────────────────────────────┴───────────────────────────┘
                                                   ▼
        Bootstrap.run（sRan once 守卫；三条路谁先到谁拉起，其余只补空）
          ├─ 建 ScanReport（后端/API/框架版本/进程/App 版本）
          ├─ ScanDialog.install(cl)        ← 挂 android.app.Activity#onResume（弹窗入口先就绪）
          ├─ ModulePrefs.install(ctx)      ← 四个运行时开关（v1.5.0，§9.1）
          ├─ LoginState.install(ctx, cl)   ← A 层判定要用
          ├─ 主进程 ? Hooker.scan(...) : Hooker.markAllSkipped(...)
          ├─ 排补扫：+3s / +10s 只重试「还没挂上」的项
          ├─ recordScanHealth(report)      ← 全未命中 → 落盘 lastScanEmpty=true（§8）
          └─ Notifier.injected(ctx)        ← 成功 Toast（幂等，只在主进程；受偏好门控）
                     │
        Activity.onResume(after) ──► ScanDialog.maybeSchedule(activity)
                                       ├─ 跳过 splash 页、跳过非本 App 的 Activity
                                       ├─ 门控（见 §8；含 scanPopupEnabled / lastScanEmpty）
                                       ├─ 等 1.2s 校验宿主还活着，才 show
                                       ├─ show 成功后才写 lastShownStamp
                                       └─ Dialog（纯代码自绘卡片；扫描走 ScanRunner 流）
```

几个刻意的选择：

| 选择 | 理由 |
| --- | --- |
| **三条路彼此隔离**（每步单独 try/catch） | v1.1.0 的教训：一条 `NoSuchMethodException` 吞掉了整个安装（见 §4.1）。现在失败只丢一步，其余照挂 |
| `attachBaseContext` 只捕获、不做重活 | 有些壳会在 attach 阶段替换 base context，此时 Context 还不稳定；也不该拖慢启动 |
| 先上 `ContextWrapper`、再用 `Instrumentation`、最后 `Application#onCreate` | 覆盖面从大到小：壳（Tinker 等）重写 `attachBaseContext` 且不调 super 时第 1 条会哑，第 2/3 条兜住；反过来某些 ROM 的 `Instrumentation` 签名有差异时第 1/3 条兜住 |
| 三条路都通向 `Bootstrap.run`（幂等） | 阶段 2 不再只绑死在 `Application.onCreate` 上；`callApplicationOnCreate` 发现还没跑就补一次 |
| 只取**第一次**有效 Context | 之后 Activity/Service 的 attach 一律直接放行；否则全局 Context 会被某个随时 destroy 的 Activity 顶掉 |
| 额外排 2s 兜底 | 少数 App/壳不调 `Application.onCreate`，否则永远不会挂钩。`Bootstrap` 自带 once 守卫，重复调用无害 |
| 挂 `android.app.Application` 这个 **boot 类**，不是业务 Application 子类 | 与混淆无关，改名不会失效；子类的 `super.onCreate()` 会落到我们挂的方法上 |
| 成功 Toast 在「捕获到 Context 那一刻」发，`Bootstrap.run` 末尾幂等补一次（仅主进程） | 用户很可能没有 adb，Toast 是他唯一能当场确认「模块活着」的信号；子进程不发，免得一次启动弹两条 |
| 补扫只重试未挂项 | 业务类常常懒加载，第一轮 MISSING 不代表 App 更新了；但已挂上的不用再看 |

### 4.1 v1.1.0 为什么完全没生效（根因复盘）

**现象**（LSPosed 2.2.1 导出日志，`com.dtdream.publictransit` 每次启动都一模一样，
主进程 pid 24247 / 11468 与 `:pushservice` 各一遍）：

```
I/LSPosedFramework HZPT: modern entry 已加载: api=102 framework=LSPosed 2.2.1 proc=com.dtdream.publictransit
I/LSPosedFramework HZPT: inject: 开始 ... backend=modern api=102 framework=LSPosed 2.2.1 module=1.1.0
E/LSPosedFramework HZPT ERROR: inject: 安装失败（已放行，App 不受影响）
java.lang.NoSuchMethodException: android.app.Application.attachBaseContext [class android.content.Context]
	at io.github.winmerdx.ridecode.Injector.installApplicationHooks(Injector.java:71)
	at io.github.winmerdx.ridecode.Injector.install(Injector.java:58)
```

**根因**：v1.1.0 是这样找方法的：

```java
Class<?> application = Class.forName("android.app.Application", ...);
Method attachBaseContext = application.getDeclaredMethod("attachBaseContext", Context.class); // 必抛
```

`attachBaseContext(Context)` **不声明在 `android.app.Application` 上，它声明在父类
`android.content.ContextWrapper`**。`getDeclaredMethod` 只看本类自己声明的方法（不含继承），
所以这一行 100 % 抛 `NoSuchMethodException`。

本机 `android.jar`（API 33）里的硬证据（`cache\evidence-declaring-class.py`，
输出存 `logs\evidence-declaring-class-20261207.out.txt`）：

```
android/content/ContextWrapper.class  → DECLARED attachBaseContext (Landroid/content/Context;)V
android/app/Application.class         → not declared attachBaseContext  → getDeclaredMethod() would throw
android/app/Application.class         → DECLARED onCreate ()V
android/app/Instrumentation.class     → DECLARED callApplicationOnCreate (Landroid/app/Application;)V
android/app/Activity.class            → DECLARED attachBaseContext / onCreate
android/app/Service.class             → DECLARED attachBaseContext / onCreate
```

也就是说：**同一个类里 `onCreate` 找得到、`attachBaseContext` 找不到** ——
v1.1.0 恰好把「找得到的那个」放在了「找不到的那个」后面，于是第一个异常就终止了整段安装。

**为什么后果是「完全没生效」而不仅是「少一个钩子」**：当时 `installApplicationHooks`
整体被 `Injector.install` 的 try/catch 包着，异常一抛就跳到 catch，
后面的 `onCreate` 钩子、`Bootstrap`、弹窗、业务扫描**全部没执行**。
所以真机上表现为：没有弹窗、没有 `HZPT` 日志、行为一模一样 —— 用户只能得出「好像也没发生什么」。

**三条修正（缺一不可）**：

1. **改对类**：`ContextWrapper.class.getDeclaredMethod("attachBaseContext", Context.class)`。
2. **改结构**：`installContextHooks` 里每一步单独 try/catch，返回成功条数；`install()` 只在 0 条时记 ERROR。
   这样单条路径失效（壳重写了方法、ROM 改了签名）只会丢一步，不会重演「一条异常吞掉一切」。
3. **改可观测性**：每条失败都 `Log.e` 打出**具体方法名 + 异常类型/消息**（不再只有一句笼统的「安装失败」），
   外加一条 Toast，让下次远程诊断不用再靠猜。

> 这条坑在 `Injector.java` 的类注释里也写了一遍（「★ v1.1.0 为什么完全没生效」），
> 任何后续改动想「顺手把 ContextWrapper 换回 Application」都会先看到它。

---

## 5. 幂等与「绝不崩目标进程」

四条兜底，从外到内：

1. **每条捕获路径自己 try/catch**（v1.1.1 新增，最外层）：`installContextHooks` 里三条路径
   各包一层，失败只跳过那一条并把「方法名 + 异常类型/消息」打进日志；`install()` 只在 0 条成功时记 ERROR。
   —— 这就是 v1.1.0 翻车的结构性修正：**再也不允许「一条异常吞掉整段安装」**。
2. `Injector.install` 全程 `try/catch(Throwable)` —— 框架层失败只留日志。
3. `Bootstrap.run` 全程 `try/catch`，失败时目标 App 照常启动，并给一条「注入失败」Toast。
4. 每个钩子体（`HookApi.Callback` 的实现）内部再包一层 `try/catch`，
   失败时**不设返回值、不设异常**（放行），并在日志里留一行 `WARN`。
5. `Log` 的两个 sink 都是「失败即静默」；且 catch 块里只调用一定存在的
   `android.util.Log`（boot 类），不会出现「兜底代码又碰到同一个缺失类」那种
   从 catch 里逃出去的二次崩溃（构建指南 ⑤-b 的指纹）。

`Log` 里连 `android.util.Log` 都是用反射取的，所以这个类在纯 JVM 上也能加载
（离线自检 / 单测友好），不依赖 Android 运行时。

---

## 6. 目标表与五条铁律

### 6.1 表的结构

`Targets.TARGETS` 是一个 `Target[]`，每项包含：

```
id, layer, title, className, methodName, paramTypes, optional, enabled,
kind, mode, process, intValue, strValue, note
```

- `layer`：层号 `T1-A / T1-B / T1-G / PROBE`（另有一节不带 Target 的：`TRACE` 追踪点），弹窗每行的开头。
- `title`：一句话说明（弹窗紧跟状态词之后）。
- `paramTypes == null` → 按名字挂**所有重载**
- `paramTypes.length == 0` → 精确零参
- 否则按 `{"ib.z", "java.lang.String", "android.os.Bundle", ...}` 精确匹配
- `enabled`：本模块的「开关界面」——`false` 的项不挂钩，弹窗显示 ⚪DISABLED。
  默认值集中在 `Targets.ENABLE_A / ENABLE_B / ENABLE_G / ENABLE_TC / ENABLE_A_SIBLINGS / ENABLE_PROBE / ENABLE_TRACE`
  （v1.7.0 已删除 `ENABLE_C / ENABLE_D / ENABLE_E / ENABLE_F` —— 那四条层从未在真机上命中过）。
- `kind`：钩子体语义（`KIND_MODE` / `KIND_A_EXPIRY_EVENT` / `KIND_B_SDK1006` / `KIND_G_BG_RESTART`）。
- `mode`：仅 `KIND_MODE` 有意义（`MODE_OBSERVE` / `MODE_FORCE_TRUE|FALSE|INT|STRING`）。
- `optional`：`true` 的项缺失只报 ⚠OPTIONAL-MISSING，**不计入**「模块未生效」判定。
- `process`：`PROC_MAIN`（默认，只在主进程挂）/ `PROC_ALL`。

填表用三个工厂方法（表本身读起来像清单）：

```java
Target.skip(...)    // A/B/E：before 短路
Target.force(...)   // C/F：恒返回值
Target.observe(...) // 探针：只观察
```

怎么填表写在 `Targets.java` 的类注释里，分析员直接照着改数组。

### 6.2 铁律落地（构建指南 ④）

| 铁律 | 落地位置 |
| --- | --- |
| 1 失败即放行 | `HookApi.LegacyHook` / `ModernHook` 双 try/catch；`TargetCallback.beforeSkip` 与 `HookImpl` 各自再一层；`TargetCallback.after` 也有一层 |
| 2 绝不伪造对象 | 只有 `boolean/int/long/String` 四种返回类型允许改写，类型不符只报一次 ERROR 后转为纯观察；**短路只对 void 方法生效**（两个后端都会再校验一次返回类型，非 void 一律放行并记 WARN） |
| 3 跳过对象契约 | `Hooker.FORBIDDEN` 黑名单（equals/hashCode/toString/clone/finalize/…）直接拒绝挂钩 |
| 4 去重 | `Hooker.HOOKED`（`Set<String>`，类#方法#签名）→ 补扫不会重复挂；⚪DISABLED 的项永不进补扫 |
| 5 保留观察模式 | `TargetCallback.after` 每次命中先打 `hit <id> <签名> -> <原值>`；业务钩子打 `observed <签名或层号> <关键值> (acting=skip/pass)`，**首次命中才打完整签名** |

### 6.3 `beforeSkip`——v1.1.0 唯一的框架层增补

A/B/E 三个挂钩点的语义是「**拦住这一步**」，不是「改它的返回值」：
`onEventMainThread` 里 `finish()` 和 `onError` 里的 `post(ib.z)` 都是 void 方法内部的副作用，
等到 after 阶段一切都已经发生了。所以 `HookApi.Callback` 增加了一个方法：

```java
/** 返回 true = 不执行原方法体（仅 void 方法；非 void 一律放行并 WARN）。 */
public boolean beforeSkip(Object thisObject, Object[] args) throws Throwable { return false; }
```

- legacy：`beforeHookedMethod` 里 `param.setResult(null)` 短路（Xposed 原生语义）。
- modern：`intercept` 里**不调用** `chain.proceed()`，直接返回 `null`。
- 两个后端各自独立校验返回类型，所以「短路一个非 void 方法」在字节码层面不可能发生。

这一项是**加法**：其余框架行为（双入口、幂等、弹窗、观察日志、去重）一行没改。

---

## 7. HookApi 门面：两种后端，一个协议

业务代码只认这套协议：

```java
abstract class Callback {
    void before(Object thisObject, Object[] args)              // 原方法执行前
    Object after(Object thisObject, Object[] args, Object result)  // 返回 KEEP = 保留原值
}
```

两个后端的翻译方式：

| | legacy (`de.robv`) | modern (`libxposed` API 102) |
| --- | --- | --- |
| 挂钩 | `XposedBridge.hookMethod(Method, XC_MethodHook)` | `api.hook(method).intercept(Hooker)` |
| before | `beforeHookedMethod` | interceptor 里 `chain.proceed()` 之前 |
| after | `afterHookedMethod` + `param.setResult(...)` | `chain.proceed()` 之后返回值替换 |
| 日志 | `XposedBridge.log(String)` | `api.log(priority, TAG, msg)` |
| API 版本 | `XposedBridge.getXposedVersion()` | `api.getApiVersion()` |
| 框架名/版本 | 常量 `"XposedBridge/legacy"` + 版本号 | `api.getFrameworkName()/getFrameworkVersion()` |

`hookAllMethods` 在 modern 侧是我们自己实现的（遍历 `getDeclaredMethods()` 按名过滤），
因为 libxposed 的 `hook()` 只接受单个 `Executable`。

`KEEP` 是一个专用哨兵对象（`HookApi$Keep`），不是 `null`——否则没法区分
「void 方法的 null 返回值」和「Hook 不改」。

---

## 8. 扫描弹窗语义（v1.5.0 重做）

> 界面细节（文案全文、颜色、尺寸、真机截图位）在 **`docs/09-scan-ui.md`**。
> 本节只讲「什么时候弹、弹之前依据什么判断、状态怎么流转、日志留什么」。

### 8.1 触发条件

```
模块版本变化  OR  目标 App versionCode 变化  OR  首次安装（installId 不存在）
OR  上一轮扫描全部未命中 / 从未成功扫描过（lastScanEmpty=true，v1.1.1）
AND  ModulePrefs.scanPopupEnabled == true（v1.5.0 的运行时开关）
```

戳的格式：`<moduleVersion>/<moduleVersionCode>/<appVersionCode>`，
例：`1.5.0/7/111`。任一字段变了，下次启动就弹一次。

第四条是为了堵「只弹一次，而那次恰好是坏的」这个洞：v1.1.0 在真机上完全没注入成功，
而那唯一一次弹窗的资格早就被消耗掉了，用户此后再也没有任何可见反馈。
现在 `Bootstrap` 每轮扫描结束都会把结论写进 `State.lastScanEmpty`：

| 本轮结果 | lastScanEmpty | 下次启动 |
| --- | --- | --- |
| 至少挂上一个钩子 | `false` | 回落到「版本戳变化才弹」 |
| 全部 MISSING / ERROR（`ScanReport.nothingWorked()`） | `true` | **每次都弹**，直到修好为止 |
| 从没跑过扫描（键缺失） | 默认 `true` | **每次都弹** |

> 只在**主进程**写这个键：子进程（`:pushservice`）的「全部 SKIPPED」不是失败，
> 不能污染主进程的判定。

v1.5.0 起这条链路外面还有一个**用户开关**：`ModulePrefs.scanPopupEnabled`（默认 true，
键 `scanPopupEnabled`，存在目标 App 自己的 prefs 里）。它只门控「启动时自动弹」——
`ScanDialog.show(activity)` 这个**主动**入口不受它影响（用户点开设置就要能自己看）。
另有代码级兜底 `State.setForceShowNextLaunch(true)`（调试用，弹一次后自动清除）。

### 8.2 门控顺序（`ScanDialog.maybeSchedule`）

```
1. 进程内 AtomicBoolean sShown：一个进程只成功弹一次
2. ModulePrefs.scanPopup()==false               → 不弹
3. !(first || stampChanged || force || lastScanEmpty) → 不弹
4. 尝试次数用尽（≥3）→ 给一条兜底 Toast（同样受 scanPopupEnabled 管）
5. Handler.postDelayed(1200ms) → ShowTask：宿主还活着才 show
6. show 成功 → 才写 lastShownStamp（commit，同步）+ 生成 installId + 清 force 标记
```

**活着的宿主才弹**（v1.3.0 的真机教训，v1.5.0 原样保留）：弹窗挂在 `Activity.onResume` 上，
onResume 之后再等 1.2s 确认宿主没被销毁；存活 <1s 就记
`dialog: 宿主提前销毁（…），下次启动重试（不写 lastShownStamp）`，
把名额让给下一个 Activity（进程内最多 3 次）。

**戳只在 show 成功之后落盘**是关键：v1.2.0 是先落盘再 show，宿主瞬时销毁时会「丢一次就永远丢」。

宿主筛选：跳过 `splash` 页（按类名含 `splash` 判断），跳过 classloader 不是本 App 的 Activity，
跳过已 `isFinishing()/isDestroyed()` 的宿主。整个流程 try/catch，弹窗失败不影响 App，
最后还有一条兜底 Toast（`scanPopupEnabled=true` 时，一个进程只弹一次）。

### 8.3 两个状态：扫描中不刷屏，完成只看没过的

v1.4.0 的弹窗是**一大坨纯文本**（11 项 × 3 行 + 环境行）。用户的原话是
「信息太多、刷屏、版面丑」。v1.5.0 把它拆成两个状态：

```
                 ┌──────────────────────────────┐
        show()   │                              │
   ─────────────►│  SCANNING（扫描中）           │
                 │  · 正在检查 i / N  （大号）    │
                 │  · 当前项 shortSignature      │
                 │  · 进度条（自绘）             │
                 └───────┬──────────────┬───────┘
                         │              │
        onFinish(allPassed)   onFinish(failed>0)
                         │              │
                         ▼              ▼
                 ┌───────────────┐  ┌──────────────────────────┐
                 │ DONE_PASS     │  │ DONE_FAIL                │
                 │ ✅ 全部方法   │  │ ❌ N 项未通过            │
                 │   扫描通过    │  │ · 每个失败项：标题/原因/建议│
                 │ N/N 项·用时   │  │ · 可选未命中折叠一行      │
                 │               │  │ · 失败列表最高 40% 屏高   │
                 └───────┬───────┘  │                          │
                         │          └────────────┬─────────────┘
                         │  「重新扫描」          │
                         └──────────┬────────────┘
                                    ▼
                            回到 SCANNING
```

要点：

- **扫描中只显示一行大号进度 + 当前项名字 + 一条进度条**，绝不逐条列 11 项（这就是「不刷屏」）。
- v1.7.1 起**去掉了顶部 4dp 状态色条**（用户要求，扫描弹窗与设置面板一起）：
  状态语义只剩「结果标题文字颜色」（绿=全通过 / 橙=有异常）。
- **通过的项一个都不列**。只列失败项：`❌ 检查项名` / `缩进原因` / `缩进建议`。
- **可选未命中不计失败**：折叠成 `另有 N 项可选未命中（不影响使用）▾`，点开展开。
- **全通过**：大号 `✅ 全部方法扫描通过` + `11/11 项 · 用时 42ms` + 一行
  `modern · API 102 · 目标 3.5.14(111)`。
- `A/B 两层（primary）全落空`时不允许只报「通过」：标题会变成 `⚠️ A/B 两层未命中`，
  副标题写「模块未生效」。判定口径与 §8.6 一致（只看 primary）。
- 底部两个按钮：`重新扫描`（原地重跑，回到 SCANNING）、`关闭`。扫描中「重新扫描」置灰。
- **非阻塞**：`show()` 之后立即 return，扫描在 `hzpt-scan` daemon 线程里跑，
  所有事件回到主线程；`onFinish` 保证**恰好一次**（异常路径也走同一出口，界面不会卡在进度条）。

### 8.4 失败原因与建议（`ScanReport.Entry.reason / advice`）

每个失败项都带一个**机器可判的原因码**和一句**给人看的建议**：

| 原因码 | 弹窗里的原因文案 | 建议 |
| --- | --- | --- |
| `REASON_CLASS_MISSING` | `类不存在：CarYardsActivity` | App 可能已更新（当前 3.5.14/111），类可能改名/移除，请反馈版本号 |
| `REASON_METHOD_MISSING` | `方法不存在：期望 CarYardsActivity#onEventMainThread(ib.z)` | App 可能已更新（当前 …）；若该页尚未进入过，重启 App 再试 |
| `REASON_HOOK_FAILED` | `挂钩失败：Failed to …`（框架异常简写） | 框架侧拒绝（方法可能被内联/无法 deoptimize），重启 App 再试 |
| `REASON_DISABLED` | `常量关闭（ENABLE_* = false）` | 本次构建刻意关闭，不是故障 |
| `REASON_OPTIONAL_MISS` | `可选未命中：…` | 可选目标，按设计可以缺（**不算失败**） |
| `REASON_SKIPPED` | `已跳过：子进程…` | 非主进程 / 按策略跳过 |
| `REASON_INTERNAL` | `内部异常：…` | 反射或框架内部异常，请附日志反馈 |

老的四参构造函数仍然可用（`reason/advice` 由 `status + optional` 自动推导），所以
`Trace` 追踪点这一处调用点一个字都没改。

### 8.5 弹窗**不做**什么（边界）

- 不引用宿主任何资源 id：没有 layout/string/drawable 引用，全部字符串是本模块的字面量，
  圆角/颜色/字号全是 dp/sp + 自绘（`GradientDrawable` + 自绘 `Bar`）。宿主换主题、换资源名
  都不会让这里崩或变形，也不会在目标 App 的资源表里留痕迹。
- 不建窗口、不加权限、不开 Activity：只用 `Dialog` + 宿主 Activity 的 context。
- 弹窗读写失败一律放行：任何 `Throwable` 只记日志，绝不影响目标 App（铁律 1）。

### 8.6 注入成功的即时反馈（Toast，v1.1.1 / 偏好 v1.5.0）

弹窗只在版本变化（或 §8.1 第四条）时出现，而**用户很可能没有 adb**。
所以注入成功时当场给一条 Toast —— 这是他唯一能立刻确认「模块活着」的信号：

| 时机 | 文案 | 触发点 |
| --- | --- | --- |
| 注入成功 | `HZPT 模块已注入 · modern/api102 · 1.5.0` | 最早是 `AttachHook` 捕获到 Context 那一刻；`Bootstrap.run` 末尾再幂等补一次（谁先到谁发，只发一条） |
| 注入失败（钩子已装但 Bootstrap 崩了） | `HZPT 注入失败：见日志` | `Bootstrap.run` 的 catch（`Notifier.failedNow`） |
| 三条捕获路径全挂 | **无 Toast**（本进程连 Context 都没有，物理上弹不出来） | 只有 `Log.e` 三行 + `Notifier.markInstallFailed` |

实现纪律（`Notifier.java`）：

- 一律 `Handler(mainLooper).post(...)`，真正的 `Toast.makeText` 在 Runnable 里做 ——
  绝不在 `attachBaseContext` 阶段调 `getApplicationContext()`（那时 `mBase` 还没赋上，会 NPE）。
- 全程 try/catch：弹 Toast 失败不允许影响目标 App。
- `static AtomicBoolean` 一次性守卫 + **只主进程弹**：三条捕获路径 + 子进程交汇也只弹一条。
- 文案里的后端/API/版本是运行时拼的（`HookApi.backendName()` / `apiVersion()` / `BuildInfo.VERSION_NAME`），
  不是硬编码字符串 —— 所以 Toast 本身就是一条诊断信息：显示 `none/api0` 说明后端没连上。
- **v1.5.0：这两条受 `ModulePrefs.injectToastEnabled` 管**。判定做两次：调用点一次（早退省钱），
  `ToastTask` 里再一次 —— 最早那条路径在 `attachBaseContext` 阶段跑，那时读不到 prefs，
  只能按默认放行；等 Runnable 真正跑到主线程时 Application 一定 attach 完了，那一次才是用户的真实选择。
  T1-G 的「已阻止后台超时重启」Toast **不归这个开关**：v1.0.0 起它有自己的键
  `bgRestartToastEnabled`（关掉只静音，阻断照做）。

---

## 9. 状态存储

写在**目标 App 自己的** SharedPreferences：`context.getSharedPreferences("hzpt_ridecode", 0)`。
`State`（内部状态）与 `ModulePrefs`（用户偏好）**共用这一个文件**，谁也不另开一份。

| key | 类型 | 归属 | 含义 |
| --- | --- | --- | --- |
| `lastShownStamp` | String | State | 上次弹窗时的 `moduleVer/code/appCode` |
| `installId` | String | State | 首次生成（时间戳+随机数），用于区分「新装 / 更新」 |
| `forceShowNextLaunch` | boolean | State | 代码级兜底：true → 下次启动必弹一次 |
| `lastScanEmpty` | boolean | State | 上一轮全未命中（或从未成功扫描）→ 下次启动继续弹 |
| `scanPopupEnabled` | boolean | ModulePrefs | 启动时是否弹扫描结果（默认 true） |
| `injectToastEnabled` | boolean | ModulePrefs | 注入成功/失败 Toast（默认 true） |
| `bgRestartToastEnabled` | boolean | ModulePrefs | 「已阻止后台超时重启」那条 Toast（默认 true；v1.0.0 新增） |

> **v1.0.0 删了一个键**：`blockBgRestartEnabled`（内部版的「阻断后台超时重启」开关）。
> T1-G 是核心能力，装上就生效，不提供关闭入口 —— 键、读取方法、面板行一起删除，
> 只有构建期常量 `Targets.ENABLE_G` 还能关它（那要重新构建）。

> `popupEnabled`（v1.4.0 的旧键）已退役：`State.popupEnabled()` 现在只是
> `ModulePrefs.scanPopup()` 的别名，设置页请只用 `ModulePrefs`。

**为什么放目标 App 自己的 prefs**（构建指南 ⑦-b 的结论）：注入进程的 uid 是目标 App，
读不到模块 App 的私有目录；跨 uid 要广播 + 时间戳 + 处理「广播唤不醒对方进程」的 ROM 限制。
弹窗只发生在注入进程里，真相文件就该放在注入进程能零延迟读写的地方。

### 9.1 `ModulePrefs` 的三条纪律（v1.5.0）

1. **≤500ms 进程内缓存**：门控分布在最快路径上（T1-G 每次 `mb.j#c()`），
   按指南 §7.2「per-call 门控不能每次读盘」。设置页切开关 → 最多半秒全进程生效；
   `set()` 会**立刻**刷新缓存，所以「切完马上试」也是对的。
2. **fail-open**：读不到 prefs（`attachBaseContext` 阶段没有 `mBase`、或注入异常）→ 返回调用方给的
   默认值（全 true）。开关坏了绝不能让 A/B 的核心功能跟着失效。
3. **首次运行写默认值**：三个键不存在时写一遍（值 = 默认值），设置页才能「读到真实状态」而不是
   「键不存在」。写失败只记日志，不阻塞任何功能。

调用点只有三处（A/B/G 三层**不受任何开关影响**，它们是核心功能）：

| 开关 | 门控点 | 关掉后的行为 |
| --- | --- | --- |
| `scanPopupEnabled` | `ScanDialog.maybeSchedule` | 启动时不自动弹（`show()` 仍可主动打开） |
| `injectToastEnabled` | `Notifier.injected` / `Notifier.failedNow` + `ToastTask` 二次判定 | 不弹注入 Toast（日志照打） |
| `bgRestartToastEnabled` | `Notifier.bgRestartSuppressed` + `ToastTask` 二次判定 | 阻断照做，只是不弹那条提示（日志照打） |

> v1.0.0 之前 T1-G 还有一个 `blockBgRestartEnabled` 门控，已按操作方要求删除：
> 「这说模块的核心能力呀」—— 核心修复不该有运行时关闭入口。

---

## 10. 构建流水线（无 Gradle）

```
scripts\build.ps1
  ├─ 读 $env:LSPOSED_TOOLS（缺则报错退出，绝不回退写死路径）
  ├─ . $env:LSPOSED_TOOLS\env\set-tools-env.ps1   ← 导出 AAPT2/D8/ZIPALIGN/APKSIGNER/ANDROID_JAR/XP_*/JDK_HOME
  └─ python scripts\build.py [--clean]  → 再跑 scripts\verify.py
```

`build.py` 的 9 步：

| # | 步骤 | 说明 |
| --- | --- | --- |
| 1 | 生成 `BuildInfo.java` + `assets/build-info.txt` | 版本号/时间戳在构建时注入（BuildConfig 等价物，不用 Gradle） |
| 2 | `aapt2 compile` | 全部 `src\res\**` → `cache\build\res-compiled\*.flat` |
| 3 | `aapt2 link` | manifest + 资源 + `-A` assets + min-sdk 23 / target-sdk 33 / version |
| 4 | `javac -source 8 -target 8` | `-bootclasspath android.jar`，`-classpath legacy;api;interface`（**只 compileOnly**） |
| 5 | `d8 --release --min-api 23` | → `classes.dex` |
| 6 | zip 组装 | 往 `base.apk` 追加 `classes.dex` + **APK 根的** `META-INF/xposed/{module.prop,java_init.list,scope.list}`（目录下有几个文件就搬几个，所以新加描述符不用改脚本） |
| 7 | `zipalign -f -p 4` | 必须在签名前 |
| 8 | `apksigner sign` | keystore 不存在则用 `$env:JDK_HOME\bin\keytool` 生成到 `cache\debug.keystore` |
| 9 | `apksigner verify --print-certs` + sha256 | 落地摘要 |

### 10.1 三个踩过的坑（都写进了脚本注释）

1. **`META-INF/xposed` 必须在 APK 根**，不能塞进 `assets/`。
   `src\META-INF\xposed\` 是源码位置，由 build.py 用 `zipfile` 写到 zip 根。
   `verify.py` 会同时断言「根目录有」和「assets 下没有」。
2. **d8 8.2.2 会崩在读 libxposed jar 上**。
   两个 libxposed jar 的 class file 是 `major 61`（Java 17）；d8 在解析它们时内部 NPE
   （`Cannot invoke "String.length()" because "<parameter1>" is null`），
   而且 d8 **会主动解析 classpath 里的所有类** —— 只要把它们放进 `--classpath`，构建必挂。
   解法：**javac 用三件套 classpath，d8 只给 legacy jar**（major 51）。
   代价是两条 warning（默认接口方法无法 desugar）：LSPosed 要求 Android 8.1+（API 27），
   ART 原生支持 default method，不需要 desugar；我们也不依赖任何 desugar 产物。
3. **枚举类型同样会触发 d8 内部崩溃**（避坑 #6 的实例）。
   `XposedInterface.ExceptionMode.PROTECTIVE` 直写会让 d8 去解析那个 enum 类 → 同上崩溃。
   解法：`setExceptionMode` 走**反射**（`Class.forName` + `getEnumConstants`），
   字节码里不出现该类型。语义上 `module.prop` 已经声明 `exceptionMode=protective`
   作为模块级默认，反射设置只是双保险。

### 10.2 沙箱约束带来的两个写法

- 子进程 stdout **不能用管道捕获**（`named pipe denied`）→ 一律 `Start-Process` + 重定向到文件。
- 该组合下 `Process.ExitCode` 不可靠 → `build.py` / `verify.py` 把退出码写到
  `cache\build-status.txt` / `cache\verify-status.txt`，`build.ps1` 读文件判定成败。

---

## 11. 构建后自检结果

`scripts\verify.py` 只依赖标准库 + `aapt2`，dex 用**内建解析器**读（string_ids / type_ids /
class_defs），不依赖 dexdump。最近一次运行（**v1.5.0**，`.\scripts\build.ps1 -Clean`）：
**134/134 全部通过**（`PASS：134/134 项全部通过`）。

```
apk  : output\HZPT-RideCodeFix-1.5.0.apk
size : 99,465 bytes (97.1 KB)
sha256: 9a85432a635c283c6560c274124a82a907b89582c109cd6ee38cb875a481e00a

== 1) aapt2 dump badging ==
      package=io.github.winmerdx.ridecode versionCode=7 versionName=1.5.0
  [PASS] 包名正确 · 版本号已注入 1.5.0 (7) · 与 build.py 自洽 · 产物文件名含版本号
  [PASS] minSdk=23 / targetSdk=33
  [PASS] 无 launcher activity（模块无界面，符合设计）

== 2) APK 条目 ==
  [PASS] classes.dex 136876 / assets/xposed_init 30
  [PASS] META-INF/xposed/{module.prop 1261, java_init.list 30, scope.list 26}
  [PASS] META-INF/xposed 不在 assets 下（位置正确）
  [PASS] 单 dex / 没有 .class/.jar 残留

== 3) classes.dex：Xposed API 未打进包 ==
      定义类数=68 类型引用数=198 字符串数=1914
  [PASS] legacy de.robv 包内类定义数 = 0
  [PASS] modern libxposed 包内类定义数 = 0
  [PASS] legacy / modern API 引用存在（6 / 8 个 TypeId）
  [PASS] 35 个模块类全部在包内
         ← v1.5.0 新增 ModulePrefs(+$Node) / ScanRunner(+$Summary,$Listener) / ScanDialog(+$Ui,$Bar,$MaxScroll,$Palette,$ShowTask,$ResumedHook)
  [PASS] 旧 ScanPopup 无残留（类定义 0、类型引用 0，已被 ScanDialog 替换）   ← v1.5.0 反向断言

== 4) 本次新增字符串确实进了 dex（子串 + 精确成员 + 双写法）==
  [PASS] 方法扫描 / 全部方法扫描通过 / 正在检查 / 项未通过 / 可选未命中 / 另有 · 重新扫描 · 用时 · 准备中…
  [PASS] 类不存在： / 方法不存在： / 期望  / 挂钩失败： / 常量关闭（ENABLE_* / App 可能已更新（当前
  [PASS] scanPopupEnabled / injectToastEnabled / bgRestartToastEnabled
  [PASS] SCAN: —— 本轮共  / dialog: 已显示扫描弹窗 / prefs:
  [PASS] （既有 60+ 项：A/B/G 挂钩点、TRACE 追踪点、Toast 文案，全部保持）

== 5) 描述符内容 ==
  [PASS] xposed_init → LegacyEntry；java_init.list → ModernEntry
  [PASS] module.prop 5 个键齐备且 staticScope=true（作用域静态声明）/ 全 ASCII
  [PASS] scope.list = ['com.dtdream.publictransit']（含目标包名 / 全 ASCII）
  [PASS] manifest meta-data: xposedmodule / xposeddescription / xposedminversion / xposedscope

== 6) 文件清单 ==
       136876  classes.dex
         1261  META-INF/xposed/module.prop
           30  META-INF/xposed/java_init.list
           26  META-INF/xposed/scope.list
           30  assets/xposed_init
          105  assets/build-info.txt
   （条目合计 167,168 / APK 实际 99,465 bytes）
```

第 3 项的判据值得写清楚：检查的是 **ClassDef（谁被定义在包里）而不是 TypeId（谁被引用）**。
引用 `de.robv` / `io.github.libxposed` 类型是**正常的、必须的**（入口类就得 implement/extend 它们），
被打进包才会让目标进程加载到第二份框架类 → 直接崩。所以脚本同时做反向对照：
这两套 API 的 TypeId 数必须 **> 0**，否则说明入口类根本没编译进去。

v1.5.0 另外加了一条**反向断言**：`io.github.winmerdx.ridecode.ScanPopup*` 的 ClassDef 与
`Lcom/hzpt/ridecode/ScanPopup*` 的 TypeId 都必须为 0 —— 只要还残留，就说明「新弹窗」
是叠加在旧代码上而不是替换，任务 3 就不算完成。

> **v1.5.0 的构建流水线变更（两处，都是被工具逼的）**：
> 1. `.class` 先打成 `cache/build/classes.jar` 再交给 d8 —— Windows 上 `d8.bat` 走 cmd，
>    命令行上限 ~8191 字符，v1.5.0 的类数已经超了（`The command line is too long.`）。
>    jar 只是 d8 的输入容器，dex 内容与逐个传 `.class` 完全一致。
> 2. **不要写非静态内部类**：build-tools 34 的 d8（R8 8.2.2-dev）解析「带 this$0 且外层本身是嵌套类」
>    的类时内部 NPE。最小复现 `A{B{非静态 C}}` → `A$B$C.class` 必崩；一律用具名静态嵌套类。

---

## 12. 已知边界与取舍

| 项 | 现状 | 取舍理由 |
| --- | --- | --- |
| 模块无界面 | 无 Activity，无 launcher 图标 | 需求明确；LSPosed 模块列表不需要可启动组件 |
| 作用域静态声明（`staticScope=true` + `scope.list`） | modern 侧固定为 `com.dtdream.publictransit`，用户不用勾选；legacy/npatch 侧仍靠 `xposedscope` 数组 | 用户明确要求「别让我手动找 App 勾选」。代价：想给别的 App 用时必须改 `scope.list` 重建 —— 本模块本来只服务一个 App，可接受 |
| Toast 只在主进程发 | `:pushservice` 等子进程不弹 | 一次启动弹两条会让人以为重复注入；异常信息仍会进 LSPosed 日志 |
| 三条捕获路径全挂时没有失败 Toast | 只有三行 `Log.e` | 那种情况下本进程连 Context 都没有，物理上弹不出 Toast；只能看日志（已在文档写清） |
| 业务钩子只在主进程 | `PROC_MAIN` 为默认；`PROC_ALL` 可改 | 若分析发现逻辑跑在 `:xxx` 子进程，把该项改成 `PROC_ALL` 即可 |
| `xposedminversion=102` | 与 `module.prop` 的 `minApiVersion` 一致 | modern 侧真正生效的是 `module.prop`；若 npatch 对 manifest 这个值校验过严，降到 82 即可，不影响 modern |
| d8 两条 desugar warning | 保留（不失败） | 见 §10.1-2 |
| apksigner 两条 `META-INF/xposed/* not protected by signature` warning | 保留 | 这是 v1 签名对 `META-INF/` 下条目的固有行为；v2/v3 签名覆盖整个文件，条目完整性实际受保护 |
| 弹窗写在目标 App 的 prefs | 无跨 uid 同步 | 见 §9；这比双文件+广播稳得多 |
| 开关是代码常量 | `Targets.ENABLE_*`，改完必须重建 | 需求明说「不写模块界面」；常量比 UI 少一整类状态同步问题 |
| A 层只在「已登录」时拦 | 未登录/游客态放行原逻辑 | 点快捷方式进码时，未登录本来就应该被请回首页去登录；拦掉才是更糟的体验 |

---

## 13. 挂钩点与默认策略

分层设计：**出口拦截（T1-A）+ 生产点拦截（T1-B）+ 后台超时重启抑制（T1-G）并联兜住主故障**。
（v1.8.0 删掉了原来挂在 B 层内部的 T1-C 会话自愈，见 §14 与 `13-drop-t1c.md`。）

> **v1.7.0 收尾**：`T2-C / T2-D / T2-F / T3-E` 四条早期实验层**已彻底删除** ——
> 真机日志证明它们一次都没命中（一直是 `ENABLE_*=false` 的死开关），其中 `T3-E` 还会破坏
> 正常返回导航。删除清单、还原块与前后对比见 **`12-cleanup.md`**。

依据见 `02-analysis.md` §4（原始 A~F 六处、含行号与置信度；C/D/F/E 四条经真机证伪后删除）
与 `07-root-cause-background-restart.md`（G 层，v1.4.0），实现对照见 `02-analysis.md` 末尾「实现对照」。

| 层 | 挂钩点（真实签名） | 默认 | 语义 / 副作用 |
| --- | --- | --- | --- |
| **T1-A** | `com.dtchuxing.dt_car_yard.ui.yard.activity.CarYardsActivity#onEventMainThread(ib.z)V` | **开** | before 短路：读出 `ib.z.a`（`public a:Z`）；仅当 `a==true`（「信息已过期」信号）**且** `LoginState.isLoggedIn()` 时记日志后 return（不 toast、不 finish）。`a==false`、未登录一律放行 |
| **T1-A**（兄弟） | `PayBusCodeActivity` / `BusCodeFragment` 的同名方法 | **开** | 与 A 逐字同构（同样 `finish()`）。optional 项：缺失只报 ⚠OPTIONAL-MISSING，不影响「模块是否生效」判定。~~`DoubleBusCodeActivity`~~ 那项已于 v1.8.1 删除（3.5.14 里没有这个方法，永远不会命中，见 `13-drop-t1c.md` §7） |
| **T1-B** | `com.dtchuxing.dt_car_yard.ui.yard.widget.hzbuscode.AYardPassFragment$d#onError(cn.yimatong.bean.Req)V` | **开** | before 短路：`getCode()` → 字段 `code` → `toString()` 三路读，命中 `1006` 就 return（不再投递 `ib.z(true)`）。非 1006 放行 |
| ~~T1-C~~ | ~~同上同一次调用内部：重建 `OneCard` + 重跑 `t3()`~~ | **已移除（v1.8.0）** | 真机从未触发，且成因假设是错的（冷启动直达失败 ≠ 进程活久了坏掉）。见 §14 + `13-drop-t1c.md` |
| **T1-G** | `mb.j#c()V`（public，零参 void） | **开**（`Targets.ENABLE_G`，v1.4.0） | before 短路：**栈顶是乘车码页（`TopActivity`）且已登录（`LoginState`）时跳过整个 `c()`**，其余情况放行。`c()` 的唯一副作用是 `mb.h#D1(true)` → ARouter `/app/splash` + `isfrombackground=true` → Splash 自 finish → 首页，所以跳过 == 「这次不重启」。**不改 `mb.h#D1` 本身**（推送 / Splash 自己也在用它）。成因与回退见 §15 + `07-root-cause-background-restart.md` |
| ~~T2-C~~ | ~~`c.a#a(String)Z` 恒 true~~ | **已移除** | 已验证不需要：真机从未命中；即便打开也只是「跳过本地 token 校验」，会掩盖会话态不一致的根因（`05` §4 证伪）。见 `12-cleanup.md` §2.1 |
| ~~T2-D~~ | ~~`ac.m0#b()` 恒 false（强制 H5）~~ | **已移除** | 已验证不需要：属于「换实现路径」而非修当前路径，且依赖 H5 url 已下发。见 `12-cleanup.md` §2.2 |
| ~~T2-F~~ | ~~`mb.k#d()` 恒 false（视为已登录）~~ | **已移除** | 已验证不需要：`LoginState` 早用 `!d()` 判登录态，改它没有意义。见 `12-cleanup.md` §2.3 |
| ~~T3-E~~ | ~~`mb.h#C0()` 置空（回首页门面）~~ | **已移除（危险）** | 会破坏正常返回导航；真凶 T1-G 已定位，它没有存在理由。见 `12-cleanup.md` §2.4 |

**为什么不拦「所有事件」**：A 层的短路条件里 `a==true` 和「已登录」两个都是必须的。
`ib.z(false)` 是 App 的「正常刷新」信号（例如换了张卡），拦掉它会让码页停在旧码上；
未登录时拦掉过期退出，用户会看到一个永远取不到码的页面。保守取舍：**只跳过「过期」这一个信号**。

**没有「一个都没挂上就全禁用」的逻辑**：每层独立挂钩、独立报状态。
某层因 App 更新而 MISSING，其它层照常生效 —— 只有在 A、B 两层都没挂上时，
弹窗才判定「模块未生效」。这样从「B 还能兜住」退化到「完全失效」时，用户看得见差别。

---

## 14. ~~T1-C 会话自愈~~ —— **v1.8.0 已整层删除**

> 删除清单、证据与回退方式：**`13-drop-t1c.md`**。原设计文档 `05-session-refresh.md` 保留（附更正注记）。
> 原代码留在 `archive/dropped-t1c-20261207/SessionRefresh.java`。

**为什么删**：它修的是「1006 时重建一码通 SDK 实例」，而它成立的前提是一条**错误推断**——
当时把「先启动过一次再进码页就能出码」误读成「杀进程重开就能出码」，于是认定 1006 的成因是
「进程活久了 SDK 本地密钥态坏掉」。实际观测是：**冷启动直达码页会失败（跳回首页），
先正常启动过一次、再进码页就能出码**。真机日志里这条自愈一次都没触发过
（1006 判定点 `c.a#a(token)` 返回 `true`，token 从来是一致的），属于「猜想的、没用的」代码。

**现在 1006 只拦不修**：T1-B 命中 1006 仍然 `return true`（不投递 `ib.z(true)`、不 finish），
页面留在码页；用户下拉刷新或重新进页面即可重新取码。行为与 1.7.x 在「自愈未触发」时完全一致。

## 15. T1-G 后台超时重启抑制（v1.4.0）

> 成因、时序、静态证据全文：`07-root-cause-background-restart.md`。
> 一句话：**App 在后台待超过阈值（`show_splash_interval_time` 秒）后，任何页面 `onStart`
> 都会经 `BaseMvpActivity` 调到 `mb.j#c()` → `mb.h#D1(true)` → 重新拉起 Splash → Splash 自
> finish → 露出首页**。所以「闲置一段时间再点快捷方式」必然闪一下回首页。

### 15.1 两个新增/变动的类

| 类 | 作用 | 纪律 |
| --- | --- | --- |
| `TopActivity`（新） | 栈顶 Activity 追踪：挂 `Activity#onStart` / `onResume`（记录）与 `#onDestroy`（清空同一实例），对外 `name()` / `isRideCodePage()` | 只存 `WeakReference<Activity>`（构建指南 §9 #4/#5）；只记 `com.dtchuxing.` 前缀；全程 try/catch；不改任何返回值 |
| `HookImpl`（增） | `gSuppressRestart()`：G 层的 before 短路判定 | 失败即放行；非 void 一律不跳过；不动 `mb.h#D1` |

`TopActivity` 为什么**同时**挂 `onStart`（而不是只挂 `onResume`）：
`mb.j#c()` 的调用点在 `BaseMvpActivity#onStart()` 里、排在 `invoke-super onStart()` **之后**；
Android 时序是 onStart → onResume，所以 `c()` 执行时 onResume 还没发生 —— 只挂 onResume 会让
`c()` 读到**上一页或 null**，G 层永远不生效。两者共用同一个记录函数，不存在互相覆盖。

### 15.2 判定与放行（保守方向）

| 栈顶 | 登录态 | 行为 |
| --- | --- | --- |
| 不是码页 | 任意 | 放行（从首页/启动页进来时，「超时回 Splash」是产品本来的行为） |
| 码页 | 未登录 | 放行（本来就该回 Splash 去登录） |
| 码页 | 已登录 | 跳过整个 `c()` —— 只此一种情况干预 |

「跳过整个 `c()`」等价于「这次不重启」：静态复核确认 `c()` 的方法体除了一次 `D1(true)`
没有任何其它副作用（不写 prefs、不发事件、不改静态状态）。

### 15.3 可见信号

```
HZPT: T1-G: 阻断后台超时重启 (top=CarYardsActivity, loggedIn=true, 原逻辑会 D1(true)→Splash→首页)
HZPT: TRACE: #000042 T.bg.restart suppressed top=CarYardsActivity t=+1832ms
Toast: 已阻止后台超时重启（停留乘车码）     ← 同一进程只弹一次
弹窗: ✅[T1-G] FOUND 阻断后台超时重启 · mb.j#c()
摘要: HZPT 扫描 · A✅ B✅ G✅ C⚪ D⚪
```

### 15.4 回退

把 `Targets.ENABLE_G` 改回 `false` 并重建 —— 行为退回 1.3.0（弹窗该行显示 `⚪DISABLED`）；
`TopActivity` 可以留着空转，不影响任何判定。

---

## 16. 遗留 TODO

0. **真机验收 v1.5.0 的新界面（当前最要紧）**：安装 `output\HZPT-RideCodeFix-1.5.0.apk`，
   强停目标 App 后重开：
   - 启动时自动弹 → 应看到「扫描中：正在检查 i / N + 当前项名字 + 进度条」，**不刷屏**；
   - 结束态：全通过 = 绿色 `✅ 全部方法扫描通过` + `N/N 项 · 用时 xxms`；
     有异常 = 橙色 `M 项未通过` + 每项「原因 + 建议」（截图位见 `docs/09-scan-ui.md`）；
   - 点 `重新扫描` 应回到扫描中态并原地重跑（不必重启 App）；
   - 把 `scanPopupEnabled/injectToastEnabled/bgRestartToastEnabled`
     逐个置 false 验证门控（`adb shell` 或设置页落地后用它切），A/B/G 三层行为必须不变
     （G 层没有运行时开关，只有构建期 `Targets.ENABLE_G`）。
1. **真机验证（LSPosed + npatch 两侧）**：需要用户安装 `output\HZPT-RideCodeFix-1.5.0.apk`、
   **只启用模块**（作用域已静态声明，不用勾选）、强停目标 App 后重开，
   看 Toast 是否出现、弹窗里后端是不是 `modern`（LSPosed）/ `legacy`（npatch）、T1-A/T1-B 是不是 ✅FOUND。
2. **确认 1006 的具体成因**（`KeyBean` 不存在 vs `appToken != user_token`）：
   A/B 命中时日志里有 `event.flag` / `code` / `loggedIn`，结合 `01-architecture` 之外的
   SDK 侧诊断即可定论；若要深挖，按 `02-analysis.md` §6.2 的探针加一次性日志。
3. ~~**T1-C 的端到端验收**~~ —— 该层已于 v1.8.0 整层删除（`13-drop-t1c.md`）；1006 现在只拦不修。
4. **确认业务是否全在主进程**：目前 6 项全是 `PROC_MAIN`；若发现码页逻辑在子进程，
   把对应项的 `process` 改成 `PROC_ALL` 即可。
5. ~~**C/D/E 是否要长期保留**~~ —— **已完成（v1.7.0）**：真机验证证明 A/B/T1-G 足够，
   `T2-C / T2-D / T2-F / T3-E` 四条连同它们的常量、钩子体、显示分支一起删除，
   少了对 `c.a` / `ac.m0` / `mb.k#d` / `mb.h#C0` 的四处混淆名依赖（App 更新时少四处 MISSING 噪音）。
   删除清单与还原块见 `12-cleanup.md`。
6. **下一个任务：应用内设置入口（刻意不在本版做）**。
   v1.5.0 已经把地基铺好，设置页只需要三样东西，别重造：
   - `ModulePrefs.get(key, def)` / `ModulePrefs.set(key, value)`（键常量都在 `ModulePrefs.KEY_*`；
     自带 ≤500ms 缓存与首次运行默认值，切换后全进程最多半秒生效）；
   - `ScanRunner.start(cl, report, mainProcess, listener)`（想自己做一个「设置页里的扫描面板」时用；
     只要实现 `ScanRunner.Listener` 的四个回调即可拿到逐项进度）；
   - `ScanDialog.show(activity)`（直接复用现成弹窗，**不受 `scanPopupEnabled` 影响**，
     用户主动点「查看扫描结果」就该弹）。
   注意：设置入口本身要新增 Activity/launcher —— 那是本模块「无界面」设计的第一次破例，
   需要先确认 LSPosed 模块列表里的呈现方式（见 `03-build-and-install.md` 与 `08-icon.md`）。
   **宿主「设置」页的视图树 / 文案锚点 / A-B-C 三种注入方案已经在 `docs\10-settings-entry.md`
   里分析完毕**，按那份施工图做，不要重新逆向一遍。
