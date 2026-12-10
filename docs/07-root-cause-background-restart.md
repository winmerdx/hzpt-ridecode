---
project: hzpt-ridecode
created: 2026-12-07
updated: 2026-12-07
status: active
summary: 真凶定论 —— 「闲置一段时间后点快捷方式闪一下回首页」= mb.j#c() 的后台超时重启（mb.h#D1(true)→Splash→首页）；v1.4.0 用 T1-G 在码页+已登录时跳过它
env: Windows 11 / 目标 App com.dtdream.publictransit 3.5.14 (111) / LSPosed API 102 + legacy 双入口
---

# 07 · 根因：后台超时重启（`mb.j#c()`）

> 本文是 v1.4.0 的施工依据。**结论已由真机追踪日志 + 静态代码双向确认**，不需要再复核。
> 上一版（1.3.0 观测层）留下的问题到这里有答案了：不是 `ib.z` / 1006 / `mb.h#C0()`
> 那几条路，而是 **`BaseMvpActivity#onStart()` 里的「后台待太久 → 重开 Splash」**。

## 1. 真机时序（唯一一份全绿证据）

来源：`logs\lsposed-20261207-1127\log\modules_2026-12-07T11-05-27.168457.log`（`TRACE:` 行，
`t=+Nms` 是进程内相对时间）。点桌面「乘车码」快捷方式后的完整时序：

```
#000001 CarYardsActivity#onCreate   intent flags=0x14000000          t=+62ms
#000004 CarYardsActivity#d5()       （X4() 返回 false = 已登录，正常）
#000009 CarYardsActivity#onStart                                        t=+123ms
#000011 CarYardsActivity#onResume                                      t=+155ms
#000013 SplashActivity#onResume     intent extras=[isfrombackground:Boolean]   t=+221ms  ← Splash 被重新拉起
#000015 Activity#finish             栈：SplashActivity$b#onArrival
                                        → ExceptionHandler$a#run        t=+304ms  ← Splash 到达后自 finish
#000017 MainActivity#onCreate                                          t=+315ms  ← 露出首页
#000019 CarYardsActivity#onStop                                        t=+784ms
#000023 CarYardsActivity#onDestroy                                     t=+4627ms
```

读法：码页**起来了**（onCreate/onStart/onResume 都正常，`d5()` 也没让它退出），
然后在 onResume 之后 66ms 被 **Splash 顶掉**；Splash 自己 finish 后露出的是下层的 **首页**。
这就是用户看到的「闪一下就关掉」。

## 2. 静态证据（三处，可复核）

### 2.1 带 `isfrombackground` 重启 Splash 的唯一生产点

`mb.h#D1(Z)V`（`cache\apktool-full\smali_classes5\mb\h.smali`，public static）：

```smali
.method public static D1(Z)V
    invoke-static {}, Lcom/alibaba/android/arouter/launcher/ARouter;->getInstance()...
    const-string v1, "/app/splash"
    ... Postcard;->build(...)
    const-string v1, "isfrombackground"
    invoke-virtual {v0, v1, p0}, Lcom/alibaba/android/arouter/facade/Postcard;->withBoolean(...)
    invoke-virtual {p0}, Lcom/alibaba/android/arouter/facade/Postcard;->navigation()...
```

日志里 `SplashActivity#onResume` 的 `intent extras=[isfrombackground:Boolean]` 正是这一句打出来的。

`D1(true)` 的调用点（case-sensitive 全量 grep 的结论）：

| 调用方 | 说明 |
| --- | --- |
| `mb.j#c()` | **本故障的入口**（后台超时判定） |
| `mb.h#E1(Z,String)` | 只被 `IBusPushMessageService`（推送）调用 |
| `mb.h#L0(...)` | 只被 `SplashActivity` 自己调用 |

### 2.2 `mb.j#c()V` = 「后台超时 → 重启」

`cache\apktool-full\smali_classes5\mb\j.smali:57-100`（public，零参，void，**无其它副作用**）：

```smali
.method public c()V
    const-string v0, "background_time"
    invoke-static {v0, v1, v2}, Lac/i0;->c(Ljava/lang/String;J)J   # bg = SP.getLong(...)
    invoke-virtual {p0}, Lmb/j;->a()J                              # ts = a()
    cmp-long v0, v3, v1 ; if-eqz → 跳过                            # bg == 0 → 不重启
    cmp-long v0, v5, v1 ; if-eqz → 跳过                            # ts == 0 → 不重启（服务端没下发阈值）
    invoke-static {}, Ljava/lang/System;->currentTimeMillis()J
    sub-long/2addr v0, v3                                          # now - bg
    cmp-long v0, v0, v5 ; if-lez → 跳过                            # now-bg <= ts → 不重启
    const/4 v0, 0x1
    invoke-static {v0}, Lmb/h;->D1(Z)V                             # ★ 命中：重启 Splash
    :cond_0
    return-void
.end method
```

- 阈值：`mb.j#a()J`（`j.smali:39`）= `SP.getInt("show_splash_interval_time", 0) * 1000`（**秒 → 毫秒**，服务端下发）。
- 时间戳：`background_time` 由 `mb.j#d()`（`j.smali:102`，日志标签 `SplashManager / recordBackgroundTime`）写入 ——
  即 App 每次进后台时记一笔。所以「杀进程就好」= 进后台时间戳刚写过（或阈值为 0），条件不成立；
  「闲置一段时间又复现」= `now - background_time` 终于超过阈值。

### 2.3 谁调 `c()`：`BaseMvpActivity#onStart()`（**不是 onResume**）

`cache\apktool-full\smali_classes5\com\dtchuxing\dtcommon\base\BaseMvpActivity.smali`：

```smali
.method public onStart()V
    invoke-super {p0}, ...RxAppCompatActivity;->onStart()V     # ← 先走父类（含 Activity#onStart）
    sget-boolean v0, BaseMvpActivity;->isActive:Z
    if-nez v0, :cond_0
    const/4 v0, 0x1
    sput-boolean v0, BaseMvpActivity;->isActive:Z
    invoke-direct {p0}, BaseMvpActivity;->refreshAppGlobalConfig()V
    invoke-static {}, Lmb/a;->N()... J0()Z                     # 某个前置开关
    if-nez v0, :cond_0
    invoke-static {}, Lmb/j;->b()Lmb/j;
    move-result-object v0
    invoke-virtual {v0}, Lmb/j;->c()V                           # ★ 判定 + 可能重启
    :cond_0
    return-void
.end method
```

`BaseMvpActivity` 是所有页面（含 `CarYardsActivity`）的基类，所以**任何页面从「非活跃」变活跃**
（`isActive` 静态位从 false 变 true）都会走一次 `c()`。这就是「任何页面 resume 都会把 Splash
重新拉起来」的真实机制 —— 精确地说，是 **onStart**。

> ⚠️ 这一条直接决定了 `TopActivity` 的挂钩点：`c()` 在 `super.onStart()` **之后**执行，
> 而 onStart 早于 onResume。只挂 `Activity#onResume` 的话，`c()` 执行时读到的还是**上一个页面
> 或 null** → G 层永远不会生效。所以 `TopActivity` 同时挂 **onStart + onResume**（同一个 setter）。

## 3. 为什么「闪一下就关掉」而不是「进不去」

`SplashActivity` 是被 ARouter 以 `isfrombackground=true` 拉起的；它到达导航回调后**自 finish**：

```smali
# SplashActivity$b#onArrival(NavCallback)  —— 只做 SplashActivity.finish()
```

而当时栈里 `CarYardsActivity` 还在下面，`MainActivity` 也在（快捷方式进来时它在栈底）。
Splash finish 后露出的是**首页**，不是码页 —— 用户感知为「点了快捷方式，闪一下，回到首页」。

## 4. 修复策略：T1-G（最小干预）

| 项 | 值 |
| --- | --- |
| 层号 | `T1-G`（`Targets.LAYER_G`） |
| 目标 | `mb.j#c()V`（id `G.bg.splash.restart`，`optional=false`、primary） |
| 默认 | **开**（`Targets.ENABLE_G = true`） |
| 语义 | before 短路（`KIND_G_BG_RESTART`）：**跳过整个 `c()`** |
| 条件 | ① `TopActivity.isRideCodePage()` 为真 **且** ② `LoginState.isLoggedIn()` 为真 |
| 输入 | 新增 `TopActivity`（栈顶追踪） |

判定表：

| 栈顶 | 登录态 | 行为 | 理由 |
| --- | --- | --- | --- |
| 不是码页 | 任意 | **放行**（照原逻辑重启） | 从首页/启动页进来时，「超时回 Splash」是 App 本来的产品行为 |
| 码页 | 未登录 | **放行** | 未登录本来就该回 Splash/登录页 |
| 码页 | 已登录 | **跳过 `c()`** | 唯一需要干预的场景：用户正要出示码，页面不能被顶掉 |

为什么「跳过整个 `c()`」是安全的（不是「绕过一半逻辑」）：
`c()` 的方法体在 2.2 里已完整列出 —— **除了那一次 `mb.h.D1(true)`，没有任何其它副作用**
（不写 prefs、不发 EventBus、不改任何静态状态）。跳过它 == 「这一次不重启」，别的事情一件都没少做。

### 4.1 为什么**不动** `mb.h#D1`

1. **D1 是三条路的公共出口**：`mb.j#c()`（后台超时）、`mb.h#E1(Z,String)`（推送）、
   `mb.h#L0(...)`（Splash 自己）。在 D1 上做判断等于同时改动「推送拉起 Splash」的行为，
   而那条路**本来就是对的**（收到推送就该回 Splash 看图/看消息）。
2. **D1 没有上下文**：它只有一个 `boolean` 参数（= `isfrombackground`），既不知道调用者是谁，
   也不知道此刻前台是什么。要判断「该不该拦」必须回头去读栈顶/登录态 —— 那些信息在 D1 里
   已经拿不到了（`c()` 在 onStart 中，D1 在 ARouter 导航之后）。
3. **单一着力点便于回退**：G 只在 `c()` 这一个点上动手，回退就是把 `ENABLE_G` 改回 `false`
   重建 —— 不需要回过头确认「D1 上那段判断会不会影响推送」。

## 5. 观测与自检

新增/变更的可见信号：

```
HZPT: observed mb.j#c() top=CarYardsActivity loggedIn=true (acting=skip) — 栈顶是码页 + 已登录 → 不重启 Splash（原逻辑会 D1(true)）
HZPT: T1-G: 阻断后台超时重启 (top=CarYardsActivity, loggedIn=true, 原逻辑会 D1(true)→Splash→首页)
HZPT: TRACE: #000042 T.bg.restart suppressed top=CarYardsActivity t=+1832ms
Toast: 已阻止后台超时重启（停留乘车码）        ← 同一进程只弹一次
```

- 弹窗/摘要 Toast 里多一项：`✅[T1-G] FOUND 阻断后台超时重启 · mb.j#c()`，
  摘要行变成 `HZPT 扫描 · A✅ B✅ G✅ C⚪ D⚪`。
- 观测层（19 个追踪点）一个都没删，只把 4 个生命周期点降为「仅首次打印」，
  并把 `T.sys.finish` / `T.home.C0` / `T.sdk.checkToken` 提为「每次必打」（见 `06` §2.1）。

## 6. 回退方法（一条命令）

```powershell
# 1) 改开关：src\java\com\hzpt\ridecode\Targets.java
#      public static final boolean ENABLE_G = true;   →  false;
# 2) 重建 + 自检（版本号不变也可以，建议顺手 +0.0.1 便于区分）
.\scripts\build.ps1 -Clean
```

关掉后行为**完全退回 1.3.0**：A/B/T1-C 照旧工作，后台超时重启照旧发生
（弹窗里 G 一行会显示 `⚪DISABLED`，不影响「模块是否生效」判定 —— A/B 仍是 primary）。
`TopActivity` 就算还挂着也只是空转（G 不挂钩，没人读它），不需要一起摘掉。

## 7. 已知边界

| 边界 | 说明 |
| --- | --- |
| 只覆盖「进后台超时」这一条成因 | 推送（`E1`）、Splash 自己（`L0`）拉起 Splash 的行为**未改**，也不该改 |
| `TopActivity` 依赖「业务 Activity 会 invoke-super」 | 3.5.14 实测 `CarYardsActivity#onResume` / `BaseMvpActivity#onStart` 都 `invoke-super`；某个页面若既覆写又不回调父类，它的生命周期不会刷新记录 → G 只能放行（保守方向：宁可不拦，也不误拦） |
| 记录是「最后一个 start/resume 的 dtchuxing 页面」 | 系统对话框（权限、分享面板）不覆盖记录（只记 `com.dtchuxing.` 前缀），所以「App 页面 ↔ 系统 UI」往返不会让记录失真 |
| `ENABLE_G` 关闭时 `primaryMissing()` 仍算 A/B | 若 App 更新到 A/B 消失而 `mb.j` 仍在，弹窗**不会**喊「模块未生效」（任一 primary 挂上即算生效），但每一项仍会显示 `❌MISSING`；这是沿用既有判定语义，本版未改 |
