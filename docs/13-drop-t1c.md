---
project: hzpt-ridecode
created: 2026-12-07
updated: 2026-12-07
status: active
summary: v1.8.0 删除 T1-C「会话自愈」整层的记录：为什么删（成因结论更正：冷启动直达码页失败 ≠ 进程活久了坏掉）、删了哪些文件与常量、行为有什么变化、怎么回退、前后对比
env: Windows 11 / JDK 21 / LSPosed API 102 / 无 Gradle 构建 / 无 git
---

# 13 — 删除 T1-C 会话自愈（v1.8.0）

> 上游文档：`05-session-refresh.md`（成因分析，§3 起的施工图已废弃）。
> 相邻清理：`12-cleanup.md`（1.7.0 删掉 T2-C/T2-D/T2-F/T3-E）。

## 0. 一句话

T1-C 是「命中 1006 时重建一码通 SDK 实例、把 KeyBean 与 token 重新对齐」的一层**猜想实现**：
真机一次都没触发过，而它成立的**前提本身是误读**。1.8.0 把它整层删掉，1006 回到「只拦不修」。

## 1. 为什么删

### 1.1 成因结论更正（关键）

| | 当时的说法（错） | 实际操作方给的事实 |
| --- | --- | --- |
| 现象 | 「杀进程重开就能出码」 | **冷启动直达码页会失败（跳回首页）** |
| 得到码的原因 | 「新进程必然新建 `OneCard` → 重跑 `saveKey()`」 | **因为之前已经正常启动过一次应用**（那次把 SDK 会话建立起来了），不是「把进程干掉」得到的 |
| 由此得出的结论 | 「进程活久了 SDK 本地密钥态坏掉 → 需要主动重建」 | **存在一个短期的会话态：冷启动直达码页时它还没就位，所以取码失败并跳首页** |

一句话：**把「先启动过一次再进码页就能出码」误读成了「杀进程重开就能出码」**，于是把
「重建实例」当成了修复手段。事实方向恰好相反 —— 能出码靠的是「这个进程里 SDK 已经初始化过」。

### 1.2 真机证据

`logs/lsposed-20261207-1206/…` 里 1006 判定点 `c.a#a(token)` 返回 **`true`**（token 是一致的），
所以 T1-C 的前置条件（「1006 + token 真不一致」）从未成立，`T1-C:` 前缀的日志**一次都没出现过**。
一条从未执行过的「修复」，谈不上修复。

### 1.3 判定

按「只保留真机验证有效的层」这条纪律（`12-cleanup.md` §1 同一条），它属于**猜想的、没用的代码**，
连同它的自检项、开关、文案一起删除。

## 2. 删了什么

| 文件 | 删除内容 |
| --- | --- |
| `src/java/com/hzpt/ridecode/SessionRefresh.java` | **整个文件**（749 行：5 步反射重建 + 节流/看门狗 + 5 项自检探针）→ 原文移入 `archive/dropped-t1c-20261207/SessionRefresh.java` |
| `HookImpl.java` | `bSdk1006` 里那段「先自愈再拦」的调用与日志；1006 分支现在只 `return true` |
| `Bootstrap.java` | `SessionRefresh.install(...)`、`SessionRefresh.probe(report)`（首轮扫描后 + 补扫后两处） |
| `Targets.java` | `LAYER_TC`、`ENABLE_TC`、`TC_CHECKS`（5 项自检文案表）、`TcCheck` 类、`TC_*` 5 个 id 常量 |
| `ScanReport.java` | `mSelfChecks` 列表、`putSelfCheck`、`selfCheckSummary`、`selfCheckRatio`、文本里的「自愈链路」一节 |
| `ModulePrefs.java` | `KEY_AUTO_RECOVER`、`autoRecover()`，`KEYS`/`DEFAULTS` 4→3 项，`describe()` 改成按表拼 |
| `SettingsPanel.java` | 状态区「自愈链路 N/N 可解析」一行、「会话自愈 T1-C」开关、相关计数文案 |
| `scripts/verify.py` | 删掉 8 项 T1-C 正向断言（`saveKey` / `session refresh*` / `T1-C` / `user_token` / `config` / `g` / `OneCard` 精确名 / 开关标题），新增 **11 项反向断言**（`T1-C`、`SessionRefresh`、`ENABLE_TC`、`TC_CHECKS`、`tc.fragment.`、`tc.onerror`、`autoRecoverEnabled`、`session refresh`、`saveKey`、`自愈链路`、`取码失败，请下拉刷新`）+ 14 个源码级标识符反向断言 |
| 文档 | `01` §14（整节改为「已删除」说明）、`02` §7.1、`03`（日志表 / 开关表 / 常量表 / 排错表 / 版本历史）、`05`（顶部加更正注记、frontmatter → `stale`）、`11`（四个开关 → 三个、删「自愈链路」行）、`README` |

**刻意保留的**：`TRACE` 观测点 `T.sdk.init` / `T.yard.t3`（它们只读 `OneCard` 与 `t3()`，
是观测层的取证手段，跟自愈无关）；`archive/dropped-t1c-20261207/SessionRefresh.java`（回退用）。

## 3. 行为有什么变化

| 场景 | 1.7.1 | 1.8.0 |
| --- | --- | --- |
| 取码命中 1006 | 先试自愈（从未真正触发）→ 仍然拦掉过期事件，页面留在码页 | **只拦不修**：不投递 `ib.z(true)`、不 finish，页面留在码页 |
| 页面是否被踹回首页 | 否 | **否**（不变） |
| 运行期开关 | 4 个 | **3 个**（少「会话自愈 T1-C」） |
| 模块设置面板 | 状态区有「自愈链路 5/5 可解析」+ 4 个开关 | 少那一行、少那个开关 |
| 扫描弹窗 | 7 项 + 可选未命中折叠行 | **1.8.0 不变**（自愈那 5 项自检从来不在 7 项里）；1.8.1 起 7→6，见 §7 |
| 日志前缀 | `T1-A/T1-B/T1-C/T1-G` | `T1-A/T1-B/T1-G` |

**对用户可见的唯一变化是「设置面板少一个开关、少一行字」**，主功能行为一字未改。

## 4. 怎么回退（万一将来需要）

三步（照 `12-cleanup.md` §5 的配方同构）：

1. 把 `archive/dropped-t1c-20261207/SessionRefresh.java` 复制回 `src/java/com/hzpt/ridecode/`。
2. 恢复 `Targets.java`：`LAYER_TC = "T1-C"`、`ENABLE_TC = true`、`TC_CHECKS` 5 项与 `TcCheck` 类
   （`SessionRefresh.probe` 依赖这些 id）。
3. 恢复接线：`Bootstrap` 两处 `SessionRefresh.install/probe`、`HookImpl.bSdk1006` 里的
   `tryRecover` 调用、`ModulePrefs.KEY_AUTO_RECOVER` + `autoRecover()`、`SettingsPanel` 的开关行，
   最后同步 `verify.py`（把反向断言改回正向）。

更省事的回退：直接装 `archive/builds-20261207/HZPT-RideCodeFix-1.7.1.apk`（行为基线）。

## 5. 前后对比（1.7.1 → 1.8.0，同一套工具链）

| 指标 | 1.7.1 | 1.8.0 | 变化 |
| --- | --- | --- | --- |
| 源码文件 | 22 | **21** | −1（`SessionRefresh.java`） |
| dex ClassDef | 80 | **74** | −6 |
| dex 字符串池 | 2,118 | **1,900** | −218 |
| `classes.dex` | 155,616 B | **139,880 B** | −15,736 B |
| **APK** | 107,657 B | **99,465 B** | **−8,192 B（−7.6%）** |
| 自检项 | 170 | **169** | −1（删 8 项正向、加 11 项反向 + 14 个源码标识符） |

产物：`output/HZPT-RideCodeFix-1.8.0.apk`（99,465 B）·
sha256 `f4e5ea4c80f55548760920c1189ca8333fb75db0637e7cdecede60ac3d77c5ad` ·
`verify.py` **169/169 PASS**。

## 6. 给以后看的：故障现象的正确描述

- **现象**：从桌面「乘车码」快捷方式**冷启动**直达码页时，取码失败并跳回首页；
  **先正常打开一次应用**（Splash → 首页 → 进码页）再进码页，就能出码。
- **成因方向**：与「进程活了多久」无关，与「这个进程里一码通 SDK 会话有没有就位」有关。
  `OneCard` 只在 `AYardPassFragment.b4()` 里懒创建（`f == null` 才 new），`init` 阶梯只在
  `t3()` 里走 —— 冷启动直达时这条链没被走过，所以第一次取码会撞上 SDK 侧的会话态判定。
- **因此**：任何「重建实例 / 重跑 init」的补丁都只是**在同一进程里补一次初始化**，
  并不解决「冷启动直达时初始化没发生」这个入口问题；真正有效的仍然是本模块已保留的三层
  （T1-A 出口拦截 / T1-B 生产点拦截 / T1-G 阻断后台超时重启）。

## 7. 1.8.1：顺带删掉双码页哨兵项（`A.event.expiry.doublebus`）

删 T1-C 之后，扫描弹窗上只剩一处「猜想的、没用的」东西：`A.event.expiry.doublebus`
（双码页 `com.dtchuxing.dt_double_buscode.DoubleBusCodeActivity#onEventMainThread`）。
它当初是按报告 §5.1 的「—」登记进去的**结构哨兵**，真机每轮都显示成
「另有 1 项可选未命中（不影响使用）」。

**为什么删**（静态复核，`cache/apktool-full/smali_classes5/.../DoubleBusCodeActivity.smali`）：

- 该类 87 个方法里**没有任何 `onEvent*` 方法**，全文件 `onEvent` 0 命中；父类 `BaseMvpActivity` 也没有；
- 该类**不引用 `ib.z`**（过期事件类型），它订阅的是另一套总线 `ik.z;->subscribe(Lik/g0;)`；
- 它唯一的退出路径是用户按返回：`onBackPressed() → Activity.finish()`（:3638-3641）。

也就是说「收到过期事件 → toast + finish → 踹回首页」这条链路在双码页**不存在**，这项永远不会命中，
留着只是让弹窗多一行噪音。

**改了什么**：`Targets.TARGETS` 删 1 项（7→6）；`ENABLE_A_SIBLINGS` 的注释同步；
`TopActivity` 里的 `DoubleBusCodeActivity` **保留**（那是 T1-G 判断「栈顶是不是码页」的简名白名单，
和挂钩项无关）；`verify.py` 期望项数 7→6，并新增 2 项反向断言（`A.event.expiry.doublebus`、
`dt_double_buscode` 在 dex 与源码里 0 命中）。

**真机验证（Xiaomi 15，3.5.14/111，`logs/logcat-1.8.1-20261207-160501.txt`）**：

```
HZPT: prefs: scanPopupEnabled=true injectToastEnabled=true blockBgRestartEnabled=true
HZPT: SCAN: target A.event.expiry => 已挂钩 …
HZPT: SCAN: target B.sdk.1006 => 已挂钩 …
HZPT: SCAN: target G.bg.splash.restart => 已挂钩 (mb.j#c())
HZPT: SCAN: target A.event.expiry.paybus => 已挂钩 …
HZPT: SCAN: target A.event.expiry.buscode => 已挂钩 …
HZPT: SCAN: target probe.splash.onCreate => 已挂钩 …
HZPT: scan: rounds=1 processed=6 hooked=6 missingRequired=0 disabled=0 ms=3
HZPT: SCAN: 扫描：6 项 · 已挂钩 6 · 必需缺失 0 · 耗时 3 ms
HZPT: SCAN: —— 本轮共 6 项，通过 6，未通过 0，可选未命中 0，常量关闭 0，用时 366ms
```

弹窗实测：标题「方法扫描」/ 副标题 `模块 1.8.1 · LSPosed API 102` / `✅ 全部方法扫描通过` /
`6/6 项 · 用时 366ms`，**没有**「另有 1 项可选未命中」那一行，也没有顶部色条。
